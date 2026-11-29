package berlin.cinema

import berlin.cinema.config.AppConfig
import berlin.cinema.domain.toBerlinDateTime
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours

/**
 * The production [module] with the real catalog, HTTP client and adapters, started without any
 * request to a cinema site: no startup refresh, and the daily one set twelve hours away.
 * It catches wiring mistakes that the tests with fake sources can't see.
 */
class ProductionWiringTest {

    private val farFromNow = (Clock.System.now() + 12.hours).toBerlinDateTime().time.toString().take(5)
    private val quiet = mapOf("REFRESH_ON_STARTUP" to "false", "REFRESH_AT" to farFromNow)

    @Test
    fun `the production module starts and serves every route, with mcp switched off`() = testApplication {
        application { module(AppConfig.fromEnv(quiet)) }

        assertEquals(HttpStatusCode.OK, client.get("/health").status)
        assertEquals(HttpStatusCode.OK, client.get("/").status)
        assertTrue("\"id\":\"kant-kino\"" in client.get("/api/cinemas").bodyAsText())
        assertEquals(HttpStatusCode.ServiceUnavailable, client.get("/api/showtimes").status, "no data without a refresh")
        assertEquals(HttpStatusCode.ServiceUnavailable, client.post("/mcp").status, "no MCP without auth settings")
    }

    @Test
    fun `with WorkOS settings the production module asks for a token and names its authorization server`() = testApplication {
        val env = quiet + mapOf(
            "PUBLIC_BASE_URL" to "https://kino.example",
            "WORKOS_AUTHKIT_DOMAIN" to "test-env.authkit.app",
            "ALLOWED_USERS" to "user_owner",
        )
        application { module(AppConfig.fromEnv(env)) }
        val publicClient = createClient { defaultRequest { header(HttpHeaders.Host, "kino.example") } }

        val metadata = publicClient.get("/.well-known/oauth-protected-resource/mcp").bodyAsText()
        assertTrue("\"resource\":\"https://kino.example/mcp\"" in metadata, metadata)
        assertTrue("\"authorization_servers\":[\"https://test-env.authkit.app\"]" in metadata, metadata)

        // No token, so the JWKS is never fetched.
        val challenge = publicClient.post("/mcp")
        assertEquals(HttpStatusCode.Unauthorized, challenge.status)
        assertEquals(
            "Bearer resource_metadata=\"https://kino.example/.well-known/oauth-protected-resource/mcp\"",
            challenge.headers[HttpHeaders.WWWAuthenticate],
        )
    }
}
