package berlin.cinema.api

import berlin.cinema.config.AppConfig
import berlin.cinema.domain.ProblemCause
import berlin.cinema.module
import berlin.cinema.service.SourceProblem
import berlin.cinema.testsupport.fakeSources
import berlin.cinema.testsupport.testCatalog
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WebUiTest {

    private val config = AppConfig.fromEnv(mapOf("REFRESH_ON_STARTUP" to "false"))

    @Test
    fun `the page and its files are served at the root, with a strict content security policy`() = testApplication {
        application { module(config, testCatalog, fakeSources()) }

        val page = client.get("/")
        assertEquals(HttpStatusCode.OK, page.status)
        assertEquals(ContentType.Text.Html, page.contentType()?.withoutParameters())
        assertTrue("<script type=\"module\" src=\"app.js\">" in page.bodyAsText())
        val csp = assertNotNull(page.headers["Content-Security-Policy"])
        assertTrue("default-src 'none'" in csp && "script-src 'self'" in csp && "connect-src 'self'" in csp, csp)
        assertEquals("no-cache", page.headers[HttpHeaders.CacheControl])

        for (file in listOf("/app.js", "/app.css", "/favicon.svg")) {
            assertEquals(HttpStatusCode.OK, client.get(file).status, file)
        }
        // Every font and picture the stylesheet names exists, and the policy lets the browser load it.
        val named = Regex("""url\("([^"]+)"\)""").findAll(client.get("/app.css").bodyAsText()).map { it.groupValues[1] }.toList()
        assertTrue(named.any { it.endsWith(".woff2") } && named.any { it.endsWith(".svg") }, "found the stylesheet's files: $named")
        for (file in named) assertEquals(HttpStatusCode.OK, client.get("/$file").status, file)
        assertTrue("font-src 'self'" in csp && "img-src 'self'" in csp, csp)
        assertEquals(HttpStatusCode.NotFound, client.get("/nothing-here.js").status)
    }

    @Test
    fun `the page uses exactly the query parameters the API accepts`() = testApplication {
        application { module(config, testCatalog, fakeSources()) }

        val script = client.get("/app.js").bodyAsText()
        val declared = Regex("""const PARAMS = \[([^\]]*)]""").find(script)?.groupValues?.get(1)
        val names = Regex(""""([^"]+)"""").findAll(assertNotNull(declared, "app.js declares PARAMS")).map { it.groupValues[1] }.toSet()

        assertEquals(ShowtimeParams.ALL, names)
    }

    @Test
    fun `every value the page's controls can send is accepted by the API`() = testApplication {
        application { module(config, testCatalog, fakeSources()) }

        // The values of every <select> in the page, plus what the checkbox and the search field send,
        // plus every district the page adds to the area list from /api/cinemas.
        val page = client.get("/").bodyAsText()
        val fromSelects = Regex("""<select name="(\w+)">(.*?)</select>""", RegexOption.DOT_MATCHES_ALL).findAll(page).flatMap { select ->
            Regex("""value="([^"]+)"""").findAll(select.groupValues[2]).map { select.groupValues[1] to it.groupValues[1] }
        }.toList()
        val cinemas = AppJson.decodeFromString(CinemasResponse.serializer(), client.get("/api/cinemas").bodyAsText())
        val districts = cinemas.districts.flatMap { listOf(it.name) + it.ortsteile }.map { "area" to it }
        val sent = fromSelects + districts + listOf("excludeGenres" to "none", "film" to "Nosferatu")
        assertTrue(fromSelects.size >= 15, "found the page's select options: $fromSelects")

        for ((name, value) in sent) {
            // No data in this test, so an accepted query answers 503; a rejected one would be 400.
            val status = client.get("/api/showtimes") { parameter(name, value) }.status
            assertEquals(HttpStatusCode.ServiceUnavailable, status, "$name=$value")
        }
    }

    @Test
    fun `the page has a phrase for every cause and kind of a gap`() = testApplication {
        application { module(config, testCatalog, fakeSources()) }
        val script = client.get("/app.js").bodyAsText()

        fun phrases(name: String) = Regex("""const $name = \{(.*?)\n};""", RegexOption.DOT_MATCHES_ALL).find(script)
            ?.let { block -> Regex("""(\w+): \(source\)""").findAll(block.groupValues[1]).map { it.groupValues[1] }.toSet() }

        assertEquals(ProblemCause.entries.map { it.apiName }.toSet(), phrases("CAUSE"))
        assertEquals(SourceProblem.Kind.entries.map { it.apiName }.toSet(), phrases("KIND"))
    }

    @Test
    fun `text answers are gzipped for clients that accept it`() = testApplication {
        application { module(config, testCatalog, fakeSources()) }

        val cinemas = client.get("/api/cinemas") { header(HttpHeaders.AcceptEncoding, "gzip") }

        assertEquals("gzip", cinemas.headers[HttpHeaders.ContentEncoding])
        // The gzip magic number: the body really is compressed, not just labelled.
        val bytes = cinemas.readRawBytes()
        assertEquals(listOf(0x1f, 0x8b), listOf(bytes[0].toInt() and 0xff, bytes[1].toInt() and 0xff))
    }
}
