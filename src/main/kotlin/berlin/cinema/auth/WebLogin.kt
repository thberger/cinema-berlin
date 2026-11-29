package berlin.cinema.auth

import berlin.cinema.api.respondIndexPage
import berlin.cinema.api.webUiHeaders
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.authentication
import io.ktor.server.auth.session
import io.ktor.server.request.receiveParameters
import io.ktor.server.request.path
import io.ktor.server.request.queryString
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.sessions.SessionTransportTransformerMessageAuthentication
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.clear
import io.ktor.server.sessions.cookie
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

/** What the session cookie holds: only when the login happened. The cookie is signed, so it can't be forged. */
@Serializable
data class WebSession(val loggedInAt: Long)

private const val WEB_AUTH = "web"
private const val COOKIE = "kino_session"
private val SESSION_LIFETIME = 30.days

/** A wrong password costs a second, so guessing through a strong one takes forever. */
private val FAILED_LOGIN_DELAY = 1.seconds

/**
 * An optional password for the web page and the REST API, for as long as the service runs on a
 * public URL without a proper login.
 *
 * Without a password, [protected] is mounted as it is and nothing changes. With one:
 * - `/login` shows a password form; a correct password sets a signed session cookie for 30 days
 *   (HttpOnly, SameSite=Lax, Secure on https), and `/logout` removes it;
 * - [protected] (the REST API) and the page at `/` need that cookie. A page request without it is
 *   sent to `/login`; an API request gets `401`, which the page answers by going to the login;
 * - the static files (stylesheet, script, icon) stay public: the login page needs them, and they
 *   hold no data. `/health` and `/mcp` (its own OAuth) are not affected.
 *
 * The cookie's signing key is derived from the password, so changing `WEB_PASSWORD` logs everyone
 * out, and there is no second secret to manage.
 */
fun Route.webLogin(password: String?, secureCookie: Boolean, clock: Clock, protected: Route.() -> Unit) {
    if (password == null) {
        protected()
        return
    }
    val app = application
    app.install(Sessions) {
        cookie<WebSession>(COOKIE) {
            cookie.path = "/"
            cookie.httpOnly = true
            cookie.secure = secureCookie
            cookie.maxAgeInSeconds = SESSION_LIFETIME.inWholeSeconds
            cookie.extensions["SameSite"] = "Lax"
            transform(SessionTransportTransformerMessageAuthentication(signingKey(password)))
        }
    }
    // `authentication {}` installs the plugin or adds to it: /mcp may have installed it already.
    app.authentication {
        session<WebSession>(WEB_AUTH) {
            validate { session -> session.takeIf { clock.now().epochSeconds - it.loggedInAt < SESSION_LIFETIME.inWholeSeconds } }
            challenge {
                // Ktor's test client sends the root as an empty path; browsers send "/".
                val path = call.request.path().ifEmpty { "/" }
                if (path.startsWith("/api")) {
                    call.respondText("""{"error":"login required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                } else {
                    val here = path + call.request.queryString().let { if (it.isEmpty()) "" else "?$it" }
                    call.respondRedirect("/login?next=${here.encodeURLParameter()}")
                }
            }
        }
    }

    get("/login") { call.respondLoginPage(next = call.parameters["next"], failed = false) }
    post("/login") {
        val form = call.receiveParameters()
        val next = form["next"]
        if (matches(form["password"].orEmpty(), password)) {
            call.sessions.set(WebSession(clock.now().epochSeconds))
            call.respondRedirect(safeNext(next))
        } else {
            call.application.log.warn("Web login failed")
            delay(FAILED_LOGIN_DELAY)
            call.respondLoginPage(next, failed = true)
        }
    }
    get("/logout") {
        call.sessions.clear<WebSession>()
        call.respondRedirect("/login")
    }

    authenticate(WEB_AUTH) {
        protected()
        // The page itself; without a password the static route serves it.
        get("/") { call.respondIndexPage() }
    }
    app.log.info("The web page and the REST API need the password (WEB_PASSWORD)")
}

/** Compares digests in constant time, so the answer time tells nothing about how much of a guess was right. */
private fun matches(given: String, expected: String): Boolean =
    MessageDigest.isEqual(sha256(given), sha256(expected))

private fun signingKey(password: String): ByteArray = sha256("cinema-berlin web session\u0000$password")

private fun sha256(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())

/** Only a path on this site: "//evil.example" or "https://…" would turn the login into an open redirect. */
internal fun safeNext(next: String?): String =
    next?.takeIf { it.startsWith("/") && !it.startsWith("//") && !it.startsWith("/\\") } ?: "/"

private suspend fun ApplicationCall.respondLoginPage(next: String?, failed: Boolean) {
    webUiHeaders.forEach { (name, value) -> response.header(name, value) }
    response.header(HttpHeaders.CacheControl, "no-store")
    val error = if (failed) """<p class="status problem" role="alert">Das Passwort stimmt nicht.</p>""" else ""
    respondText(
        """
        <!doctype html>
        <html lang="de">
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width, initial-scale=1">
          <meta name="color-scheme" content="light dark">
          <title>Anmelden · Kino Berlin</title>
          <link rel="icon" href="/favicon.svg" type="image/svg+xml">
          <link rel="stylesheet" href="/app.css">
        </head>
        <body>
          <header class="top"><h1>Kino Berlin</h1></header>
          <form class="filters login" method="post" action="/login">
            <input type="hidden" name="next" value="${escapeHtml(safeNext(next))}">
            <label class="search">Passwort
              <input type="password" name="password" autocomplete="current-password" required autofocus>
            </label>
            <button type="submit">Anmelden</button>
          </form>
          $error
        </body>
        </html>
        """.trimIndent(),
        ContentType.Text.Html,
        if (failed) HttpStatusCode.Unauthorized else HttpStatusCode.OK,
    )
}

private fun escapeHtml(text: String): String =
    text.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
