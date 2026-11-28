package berlin.cinema.api

import berlin.cinema.config.AppConfig
import berlin.cinema.module
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class HealthRoutesTest {

    private val config = AppConfig.fromEnv(emptyMap())

    // Backtick names allow readable sentences as test names. This works on the JVM.
    @Test
    fun `health returns UP as JSON`() = testApplication {
        application { module(config) }

        val response = client.get("/health")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(ContentType.Application.Json, response.contentType()?.withoutParameters())
        assertEquals("""{"status":"UP"}""", response.bodyAsText())
    }

    @Test
    fun `every response carries a request id, reusing the caller's one`() = testApplication {
        application { module(config) }

        val generated = client.get("/health").headers[HttpHeaders.XRequestId]
        val echoed = client.get("/health") { header(HttpHeaders.XRequestId, "abc123") }.headers[HttpHeaders.XRequestId]

        assertNotNull(generated)
        assertEquals(16, generated.length)
        assertEquals("abc123", echoed)
    }
}
