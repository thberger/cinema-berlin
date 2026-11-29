package berlin.cinema.auth

import berlin.cinema.config.AppConfig
import berlin.cinema.module
import berlin.cinema.testsupport.TestTokens
import berlin.cinema.testsupport.fakeSources
import berlin.cinema.testsupport.testCatalog
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** `/mcp` as an OAuth resource server for WorkOS AuthKit tokens, signed here with a test key. */
class McpAuthTest {

    private val env = mapOf(
        "REFRESH_ON_STARTUP" to "false",
        "WORKOS_AUTHKIT_DOMAIN" to TestTokens.DOMAIN,
        "ALLOWED_USERS" to "user_owner, owner@example.com",
    )

    private val metadataUrl = "http://localhost:8080/.well-known/oauth-protected-resource/mcp"
    private val listTools = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}"""

    private fun withApp(extraEnv: Map<String, String> = emptyMap(), block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val config = AppConfig.fromEnv(env + extraEnv)
        // tools/list and list_cinemas need no showtimes, so there is no refresh.
        application { module(config, testCatalog, fakeSources(), jwks = { TestTokens.jwks }) }
        startApplication()
        block()
    }

    /** A real HTTP/1.1 client always sends Host; Ktor's test client doesn't (see McpEndpointTest). */
    private fun ApplicationTestBuilder.localClient() = createClient { defaultRequest { header(HttpHeaders.Host, "localhost") } }

    private suspend fun ApplicationTestBuilder.postMcp(token: String?): HttpResponse = localClient().post("/mcp") {
        token?.let { bearerAuth(it) }
        contentType(ContentType.Application.Json)
        header(HttpHeaders.Accept, "application/json, text/event-stream")
        setBody(listTools)
    }

    @Test
    fun `without a token, 401 points to the resource metadata`() = withApp {
        val response = postMcp(token = null)

        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals("""Bearer resource_metadata="$metadataUrl"""", response.headers[HttpHeaders.WWWAuthenticate])
    }

    @Test
    fun `the resource metadata names this server and AuthKit, at the path and at the root`() = withApp {
        for (path in listOf("/.well-known/oauth-protected-resource/mcp", "/.well-known/oauth-protected-resource")) {
            val metadata = Json.parseToJsonElement(client.get(path).bodyAsText()).jsonObject

            assertEquals("http://localhost:8080/mcp", metadata.getValue("resource").jsonPrimitive.content, path)
            assertEquals(listOf(TestTokens.ISSUER), metadata.getValue("authorization_servers").jsonArray.map { it.jsonPrimitive.content }, path)
            assertEquals(listOf("header"), metadata.getValue("bearer_methods_supported").jsonArray.map { it.jsonPrimitive.content }, path)
        }
    }

    @Test
    fun `an allowed user's token opens the MCP server`() = withApp {
        val mcp = Client(Implementation(name = "test-client", version = "1.0"))
        val transport = StreamableHttpClientTransport(localClient(), "/mcp", requestBuilder = { bearerAuth(TestTokens.token()) })
        mcp.connect(transport)
        try {
            assertEquals(4, mcp.listTools().tools.size)
            val cinemas = mcp.callTool("list_cinemas", mapOf("area" to "Kreuzberg"))
            assertTrue(cinemas.content.filterIsInstance<TextContent>().single().text.startsWith("5 cinemas"))
        } finally {
            mcp.close()
        }
    }

    @Test
    fun `tokens that are not for this server, or not from AuthKit, are refused with invalid_token`() = withApp {
        val refused = mapOf(
            "another resource's audience" to TestTokens.token(audience = "https://other.example/mcp"),
            "another issuer" to TestTokens.token(issuer = "https://evil.authkit.app"),
            "a key AuthKit doesn't publish" to TestTokens.token(forged = true),
            "expired" to TestTokens.token(expiresIn = (-5).minutes),
            "an AI agent's token" to TestTokens.token(claims = mapOf("sub_profile" to "ai_agent")),
            "not a JWT at all" to "not-a-token",
        )
        for ((case, token) in refused) {
            val response = postMcp(token)
            assertEquals(HttpStatusCode.Unauthorized, response.status, case)
            assertEquals(
                """Bearer error="invalid_token", error_description="The access token is invalid, expired or not for this server", resource_metadata="$metadataUrl"""",
                response.headers[HttpHeaders.WWWAuthenticate],
                case,
            )
        }
    }

    @Test
    fun `a valid token of someone not on the allowlist gets 403, which ends the sign-in`() = withApp {
        val response = postMcp(TestTokens.token(subject = "user_stranger"))

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertTrue("forbidden" in response.bodyAsText())
    }

    @Test
    fun `the allowlist also matches the e-mail claim of a WorkOS JWT template, ignoring case`() = withApp {
        val response = postMcp(TestTokens.token(subject = "user_other_id", claims = mapOf("email" to "Owner@Example.com")))

        assertEquals(HttpStatusCode.OK, response.status)
    }

    @Test
    fun `an asterisk lets every AuthKit user in`() = withApp(mapOf("ALLOWED_USERS" to "*")) {
        assertEquals(HttpStatusCode.OK, postMcp(TestTokens.token(subject = "user_anyone")).status)
    }

    @Test
    fun `the REST API and the page stay open`() = withApp {
        assertEquals(HttpStatusCode.OK, client.get("/api/cinemas").status)
        assertEquals(HttpStatusCode.OK, client.get("/").status)
        assertEquals(HttpStatusCode.OK, client.get("/health").status)
    }

    @Test
    fun `without any MCP settings, mcp is switched off rather than open`() = testApplication {
        application { module(AppConfig.fromEnv(mapOf("REFRESH_ON_STARTUP" to "false")), testCatalog, fakeSources()) }

        val response = client.post("/mcp") { contentType(ContentType.Application.Json); setBody(listTools) }

        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertEquals(HttpStatusCode.NotFound, client.get("/.well-known/oauth-protected-resource").status)
    }
}
