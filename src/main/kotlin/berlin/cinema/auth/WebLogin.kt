package berlin.cinema.auth

import berlin.cinema.api.respondIndexPage
import berlin.cinema.api.webUiHeaders
import berlin.cinema.config.AllowedUsers
import berlin.cinema.config.AppConfig
import berlin.cinema.config.WebAuthConfig
import io.ktor.client.HttpClient
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.authentication
import io.ktor.server.auth.principal
import io.ktor.server.auth.session
import io.ktor.server.request.path
import io.ktor.server.request.queryString
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.sessions.CookieConfiguration
import io.ktor.server.sessions.SessionTransportTransformerEncrypt
import io.ktor.server.sessions.SessionTransportTransformerMessageAuthentication
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.clear
import io.ktor.server.sessions.cookie
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The cookie of the shared-password login. It is signed, so it can't be forged. */
@Serializable
data class WebSession(val loggedInAt: Long)

/** The cookie of a WorkOS login. Encrypted and signed: it holds an e-mail address. */
@Serializable
data class WorkOsSession(val userId: String, val email: String?, val workOsSessionId: String?, val loggedInAt: Long)

/** Remembers, for the few minutes someone spends at WorkOS, which sign-in this browser has started. */
@Serializable
data class PendingSignIn(val state: String, val verifier: String, val next: String, val startedAt: Long)

private const val WEB_AUTH = "web"
private val PASSWORD_SESSION = 30.days
private val WORKOS_SESSION = 7.days
private val SIGN_IN_TIME = 10.minutes

/** A wrong password costs a second, so guessing through a strong one takes forever. */
private val FAILED_LOGIN_DELAY = 1.seconds

/**
 * Mounts [protected] (the REST API) and the page at `/` the way [AppConfig.webAuth] says: open,
 * behind one shared password, or behind a personal WorkOS sign-in.
 *
 * Without a login, a page request goes to `/login` and an API request gets `401`. The static files
 * stay public (the login page needs them, and they hold no data), and so do `/health` and `/mcp`,
 * which has its own OAuth.
 */
fun Route.webLogin(config: AppConfig, clock: Clock, workOsHttp: () -> HttpClient, protected: Route.() -> Unit) {
    when (val auth = config.webAuth) {
        WebAuthConfig.Open -> {
            protected()
            return
        }
        is WebAuthConfig.Password -> passwordLogin(auth, config, clock)
        is WebAuthConfig.WorkOs -> workOsLogin(auth, config, clock, workOsHttp())
    }
    authenticate(WEB_AUTH) {
        protected()
        get("/") { call.respondIndexPage() }
    }
}

/**
 * Whether the person behind this request may start a refresh. With WorkOS, only the listed users:
 * anyone may be able to sign up, and each refresh costs the cinema sites requests. Behind the shared
 * password, or on an open local service, whoever gets this far.
 */
fun ApplicationCall.mayRefresh(auth: WebAuthConfig): Boolean = when (auth) {
    WebAuthConfig.Open, is WebAuthConfig.Password -> true
    is WebAuthConfig.WorkOs -> principal<WorkOsSession>()?.let { auth.refreshUsers.allows(it.userId, it.email) } == true
}

// ---------------------------------------------------------------- shared password

private fun Route.passwordLogin(auth: WebAuthConfig.Password, config: AppConfig, clock: Clock) {
    application.install(Sessions) {
        cookie<WebSession>("kino_session") {
            cookie.secureDefaults(config, PASSWORD_SESSION)
            // The key comes from the password, so changing the password logs everyone out.
            transform(SessionTransportTransformerMessageAuthentication(sha256("cinema-berlin web session\u0000${auth.password}")))
        }
    }
    // `authentication {}` installs the plugin or adds to it: /mcp may have installed it already.
    application.authentication {
        session<WebSession>(WEB_AUTH) {
            validate { session -> session.takeIf { clock.isFresh(it.loggedInAt, PASSWORD_SESSION) } }
            challenge { call.askForLogin() }
        }
    }
    get("/login") { call.respondLoginPage(passwordForm(call.parameters["next"])) }
    post("/login") {
        val form = call.receiveParameters()
        if (matches(form["password"].orEmpty(), auth.password)) {
            call.sessions.set(WebSession(clock.now().epochSeconds))
            call.respondRedirect(safeNext(form["next"]))
        } else {
            application.log.warn("Web login failed")
            delay(FAILED_LOGIN_DELAY)
            call.respondLoginPage(passwordForm(form["next"]), problem = "Das Passwort stimmt nicht.", HttpStatusCode.Unauthorized)
        }
    }
    get("/logout") {
        call.sessions.clear<WebSession>()
        call.respondRedirect("/login")
    }
    application.log.info("The web page and the REST API need the password (WEB_PASSWORD)")
}

private fun passwordForm(next: String?) = """
    <form class="filters login" method="post" action="/login">
      <input type="hidden" name="next" value="${escapeHtml(safeNext(next))}">
      <label class="search">Passwort
        <input type="password" name="password" autocomplete="current-password" required autofocus>
      </label>
      <button type="submit">Anmelden</button>
    </form>"""

// ---------------------------------------------------------------- WorkOS

private fun Route.workOsLogin(auth: WebAuthConfig.WorkOs, config: AppConfig, clock: Clock, http: HttpClient) {
    application.monitor.subscribe(ApplicationStopped) { http.close() }
    val signIn = WorkOsSignIn(auth.clientId, redirectUri = "${config.publicBaseUrl}/auth/callback", http)

    application.install(Sessions) {
        cookie<WorkOsSession>("kino_user") {
            cookie.secureDefaults(config, WORKOS_SESSION)
            transform(encrypted(auth.sessionSecret, "session"))
        }
        cookie<PendingSignIn>("kino_sign_in") {
            cookie.secureDefaults(config, SIGN_IN_TIME)
            // A key of its own: one kind of cookie can never be passed off as the other.
            transform(encrypted(auth.sessionSecret, "sign-in"))
        }
    }
    application.authentication {
        session<WorkOsSession>(WEB_AUTH) {
            // The allowlist is checked on every request, so removing someone takes effect at once.
            validate { session ->
                session.takeIf { clock.isFresh(it.loggedInAt, WORKOS_SESSION) && auth.allowedUsers.allows(it.userId, it.email) }
            }
            challenge { call.askForLogin() }
        }
    }

    get("/login") { call.respondLoginPage(signInButton(call.parameters["next"])) }

    get("/auth/start") {
        val pending = PendingSignIn(WorkOsSignIn.randomToken(), WorkOsSignIn.randomToken(), safeNext(call.parameters["next"]), clock.now().epochSeconds)
        call.sessions.set(pending)
        call.respondRedirect(signIn.authorizeUrl(pending.state, pending.verifier))
    }

    get("/auth/callback") {
        val pending = call.sessions.get<PendingSignIn>()
        call.sessions.clear<PendingSignIn>() // good for one try only
        val code = call.parameters["code"]
        val failed = "Die Anmeldung hat nicht geklappt. Bitte versuch es noch einmal."

        // The state must be the one this browser started with. Otherwise someone else's sign-in could
        // be slipped to it with a prepared link.
        val startedHere = pending != null && clock.isFresh(pending.startedAt, SIGN_IN_TIME) && matches(call.parameters["state"].orEmpty(), pending.state)
        if (!startedHere || code == null) {
            application.log.warn("Sign-in refused: {}", if (startedHere) "WorkOS sent no code" else "no matching sign-in in this browser")
            return@get call.respondLoginPage(signInButton(pending?.next), failed, HttpStatusCode.BadRequest)
        }
        val user = signIn.redeem(code, pending.verifier)
            ?: return@get call.respondLoginPage(signInButton(pending.next), failed, HttpStatusCode.BadGateway)
        if (!auth.allowedUsers.allows(user.userId, user.email)) {
            application.log.warn("Sign-in refused for {}: not in ALLOWED_USERS", user.userId)
            return@get call.respondLoginPage(signInButton(pending.next), "Dieses Konto hat hier keinen Zugang.", HttpStatusCode.Forbidden)
        }
        call.sessions.set(WorkOsSession(user.userId, user.email, user.workOsSessionId, clock.now().epochSeconds))
        call.respondRedirect(pending.next)
    }

    get("/logout") {
        val workOsSession = call.sessions.get<WorkOsSession>()?.workOsSessionId
        call.sessions.clear<WorkOsSession>()
        call.respondRedirect(workOsSession?.let { signIn.logoutUrl(it, returnTo = "${config.publicBaseUrl}/login") } ?: "/login")
    }
    val who = when (val allowed = auth.allowedUsers) {
        AllowedUsers.Everyone -> "everyone who signs up"
        is AllowedUsers.Only -> "${allowed.entries.size} listed users" // a count: the list may hold e-mail addresses
    }
    application.log.info("The web page and the REST API need a WorkOS sign-in, open to {}", who)
}

private fun signInButton(next: String?) = """
    <div class="filters login">
      <a class="button" href="/auth/start?next=${safeNext(next).encodeURLParameter()}">Anmelden oder registrieren</a>
    </div>"""

/** Encrypts and then signs, each with its own key derived from the secret and the cookie's [purpose]. */
private fun encrypted(secret: String, purpose: String) = SessionTransportTransformerEncrypt(
    encryptionKey = sha256("cinema-berlin $purpose encrypt\u0000$secret").copyOf(16), // AES-128
    signKey = sha256("cinema-berlin $purpose sign\u0000$secret"),
)

// ---------------------------------------------------------------- common

private fun CookieConfiguration.secureDefaults(config: AppConfig, lifetime: Duration) {
    path = "/"
    httpOnly = true
    secure = config.publicBaseUrl.startsWith("https://")
    maxAgeInSeconds = lifetime.inWholeSeconds
    // Lax, not Strict: the browser must send the cookie when WorkOS sends it back here.
    extensions["SameSite"] = "Lax"
}

private fun Clock.isFresh(since: Long, lifetime: Duration): Boolean = now().epochSeconds - since < lifetime.inWholeSeconds

private suspend fun ApplicationCall.askForLogin() {
    // Ktor's test client sends the root as an empty path; browsers send "/".
    val path = request.path().ifEmpty { "/" }
    if (path.startsWith("/api")) {
        respondText("""{"error":"login required"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
    } else {
        val here = path + request.queryString().let { if (it.isEmpty()) "" else "?$it" }
        respondRedirect("/login?next=${here.encodeURLParameter()}")
    }
}

/** Compares digests in constant time, so the answer time tells nothing about how much of a guess was right. */
private fun matches(given: String, expected: String): Boolean = MessageDigest.isEqual(sha256(given), sha256(expected))

private fun sha256(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())

/**
 * Only a path on this site: "//evil.example" or "https://…" would turn the login into an open
 * redirect. Browsers drop tabs and line breaks and read "\" as "/", so neither is accepted anywhere.
 */
internal fun safeNext(next: String?): String =
    next?.takeIf { it.startsWith("/") && !it.startsWith("//") && it.none { char -> char == '\\' || char.isISOControl() } } ?: "/"

private suspend fun ApplicationCall.respondLoginPage(content: String, problem: String? = null, status: HttpStatusCode = HttpStatusCode.OK) {
    webUiHeaders.forEach { (name, value) -> response.header(name, value) }
    response.header(HttpHeaders.CacheControl, "no-store")
    val message = problem?.let { """<p class="status problem" role="alert">$it</p>""" }.orEmpty()
    respondText(
        """
<!doctype html>
<html lang="de">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <meta name="color-scheme" content="dark">
  <meta name="theme-color" content="#174a5e">
  <title>Anmelden · Kino Berlin</title>
  <link rel="icon" href="/favicon.svg" type="image/svg+xml">
  <link rel="stylesheet" href="/app.css">
</head>
<body>
  <header class="top"><div class="sky"><h1>Kino Berlin</h1></div></header>
  $content
  $message
</body>
</html>
""".trim(),
        ContentType.Text.Html,
        status,
    )
}

private fun escapeHtml(text: String): String =
    text.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
