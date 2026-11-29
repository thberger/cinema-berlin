package berlin.cinema.api

import berlin.cinema.config.AppConfig
import berlin.cinema.module
import berlin.cinema.testsupport.fakeSources
import berlin.cinema.testsupport.testCatalog
import io.ktor.client.request.get
import io.ktor.client.request.header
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
    fun `text answers are gzipped for clients that accept it`() = testApplication {
        application { module(config, testCatalog, fakeSources()) }

        val cinemas = client.get("/api/cinemas") { header(HttpHeaders.AcceptEncoding, "gzip") }

        assertEquals("gzip", cinemas.headers[HttpHeaders.ContentEncoding])
        // The gzip magic number: the body really is compressed, not just labelled.
        val bytes = cinemas.readRawBytes()
        assertEquals(listOf(0x1f, 0x8b), listOf(bytes[0].toInt() and 0xff, bytes[1].toInt() and 0xff))
    }
}
