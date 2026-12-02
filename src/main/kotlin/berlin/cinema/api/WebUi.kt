package berlin.cinema.api

import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.http.content.staticResources
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.deflate
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.matchContentType
import io.ktor.server.plugins.compression.minimumSize
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route

/**
 * Headers for the web UI's files.
 *
 * The page loads nothing from anywhere else (no CDN, no tracker), so a strict Content Security
 * Policy costs nothing and makes that a rule the browser enforces: only our own scripts, styles,
 * images and fonts, data only from our own API, no inline code, no framing.
 */
internal val webUiHeaders = mapOf(
    "Content-Security-Policy" to listOf(
        "default-src 'none'",
        "script-src 'self'",
        "style-src 'self'",
        "img-src 'self'",
        "font-src 'self'",
        "connect-src 'self'",
        "base-uri 'none'",
        "form-action 'self'",
        "frame-ancestors 'none'",
    ).joinToString("; "),
    "X-Content-Type-Options" to "nosniff",
    // Booking links open the cinemas' sites; they don't need to know where the click came from.
    "Referrer-Policy" to "no-referrer",
)

/**
 * The web UI: plain HTML, CSS and JavaScript from `src/main/resources/web`, served at `/`.
 * No build step and no server-side rendering: the page fetches everything from `/api`.
 *
 * `no-cache` means "revalidate before use", so a deploy reaches every phone on the next load.
 */
fun Route.webUi() {
    staticResources("/", "web", index = "index.html") {
        cacheControl { listOf(CacheControl.NoCache(null)) }
        modify { _, call -> webUiHeaders.forEach { (name, value) -> call.response.header(name, value) } }
    }
}

/** The page at `/` with its headers, for when a route serves it instead of [webUi] (the web login). */
suspend fun ApplicationCall.respondIndexPage() {
    val page = requireNotNull(object {}.javaClass.getResource("/web/index.html")) { "web/index.html not found" }.readText()
        // Only behind a login is there something to log out of.
        .replace("<!-- logout -->", """<a class="logout" href="/logout">Abmelden</a>""")
    webUiHeaders.forEach { (name, value) -> response.header(name, value) }
    response.header(HttpHeaders.CacheControl, "no-cache")
    respondText(page, ContentType.Text.Html)
}

/**
 * gzip (or deflate) for our text responses: a whole day of showtimes shrinks from ~190 KB to a
 * fraction, which matters on a phone. Only the listed types: the MCP endpoint (Phase 7) streams
 * server-sent events, and compressing those would buffer the stream.
 */
fun Application.installCompression() {
    install(Compression) {
        val compressible = arrayOf(
            ContentType.Application.Json,
            ContentType.Text.Html,
            ContentType.Text.CSS,
            ContentType.Text.JavaScript,
            ContentType.Application.JavaScript,
            ContentType.Image.SVG,
        )
        gzip {
            priority = 1.0
            matchContentType(*compressible)
            minimumSize(1024)
        }
        deflate {
            priority = 0.9
            matchContentType(*compressible)
            minimumSize(1024)
        }
    }
}
