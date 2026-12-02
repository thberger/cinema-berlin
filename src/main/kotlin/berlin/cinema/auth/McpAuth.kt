package berlin.cinema.auth

import berlin.cinema.config.AllowedUsers
import berlin.cinema.config.AppConfig
import berlin.cinema.config.McpAuthConfig
import com.auth0.jwk.JwkProvider
import com.auth0.jwk.JwkProviderBuilder
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.auth.AuthenticationChecked
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.authentication
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.auth.principal
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.util.concurrent.TimeUnit

/** The name of the JWT authentication that guards `/mcp`. */
private const val MCP_AUTH = "mcp"

/** WorkOS signs tokens for AI agents with the same keys; they are not a user signing in. */
private const val AGENT_PROFILE = "ai_agent"

/** Clock skew between WorkOS and this server that a token's `exp` and `iat` may have. */
private const val LEEWAY_SECONDS = 30L

/**
 * OAuth 2.0 Protected Resource Metadata (RFC 9728): tells a client like Claude which authorization
 * server issues tokens for this resource. Claude uses the first authorization server listed.
 */
@Serializable
private data class ProtectedResourceMetadata(
    val resource: String,
    // @SerialName keeps Kotlin names in camelCase while the JSON uses the RFC's snake_case.
    @SerialName("authorization_servers") val authorizationServers: List<String>,
    @SerialName("bearer_methods_supported") val bearerMethodsSupported: List<String> = listOf("header"),
    @SerialName("resource_name") val resourceName: String = "Kino Berlin",
)

/** The production key source: AuthKit's JWKS, cached for a day and fetched at most ten times a minute. */
fun workOsJwks(config: McpAuthConfig.WorkOs): JwkProvider =
    JwkProviderBuilder(URI(config.jwksUrl).toURL())
        .cached(10, 24, TimeUnit.HOURS)
        .rateLimited(10, 1, TimeUnit.MINUTES)
        .build()

/**
 * Mounts `/mcp` the way [AppConfig.mcpAuth] says.
 *
 * With WorkOS, `/mcp` is an OAuth resource server as the MCP authorization spec describes:
 * - `/.well-known/oauth-protected-resource/mcp` (and the root form, which clients try next) names
 *   AuthKit as the authorization server;
 * - a request without a valid token gets `401` with `WWW-Authenticate: Bearer resource_metadata="…"`,
 *   which is how Claude discovers where to sign in;
 * - a valid token must be signed by AuthKit's keys, issued by AuthKit (`iss`), meant for this very
 *   server (`aud` = [AppConfig.mcpResource]) and not expired;
 * - a valid token of someone not on the allowlist gets `403`, which Claude treats as final instead
 *   of asking to sign in again.
 *
 * @param mountMcp mounts the MCP endpoint itself on the route it is given.
 * @param jwks where the token signing keys come from; tests pass their own.
 */
fun Application.installMcp(config: AppConfig, jwks: (McpAuthConfig.WorkOs) -> JwkProvider, mountMcp: Route.() -> Unit) {
    when (val auth = config.mcpAuth) {
        McpAuthConfig.None -> {
            if (config.publicBaseUrl.startsWith("https://")) {
                log.warn("MCP_AUTH=none on {}: /mcp is open to everyone. Use it for local development only.", config.publicBaseUrl)
            }
            routing { mountMcp() }
        }
        McpAuthConfig.NotConfigured -> {
            log.warn("/mcp is off: set WORKOS_AUTHKIT_DOMAIN and ALLOWED_USERS to protect it with WorkOS, or MCP_AUTH=none for local development")
            routing {
                route("/mcp") {
                    handle { call.respondText("""{"error":"MCP is switched off on this server"}""", ContentType.Application.Json, HttpStatusCode.ServiceUnavailable) }
                }
            }
        }
        is McpAuthConfig.WorkOs -> {
            installWorkOsAuthentication(auth, config.mcpResource, metadataUrl(config), jwks(auth))
            routing {
                protectedResourceMetadata(config.mcpResource, auth.issuer)
                authenticate(MCP_AUTH) {
                    install(Allowlist) { allowedUsers = auth.allowedUsers }
                    mountMcp()
                }
            }
            log.info("/mcp accepts WorkOS tokens from {} for {}", auth.issuer, config.mcpResource)
        }
    }
}

/** RFC 9728 §3.1: the well-known path with the resource's path appended. */
private fun metadataUrl(config: AppConfig): String = "${config.publicBaseUrl}/.well-known/oauth-protected-resource/mcp"

private fun Application.installWorkOsAuthentication(auth: McpAuthConfig.WorkOs, resource: String, metadataUrl: String, jwks: JwkProvider) {
    // Not `install(Authentication)`: the web login may have installed the plugin, and a second install fails.
    authentication {
        jwt(MCP_AUTH) {
            // Signature (key by the token's `kid`), `iss`, `aud`, `exp`: all checked by java-jwt.
            verifier(jwks, auth.issuer) {
                withAudience(resource)
                acceptLeeway(LEEWAY_SECONDS)
            }
            validate { credential ->
                val payload = credential.payload
                when {
                    payload.subject.isNullOrBlank() -> null
                    payload.getClaim("sub_profile").asString() == AGENT_PROFILE -> null
                    else -> JWTPrincipal(payload)
                }
            }
            challenge { _, _ ->
                // RFC 6750: no error code when there was no token at all, invalid_token when there was one.
                val hadToken = call.request.headers[HttpHeaders.Authorization] != null
                val error = if (hadToken) """error="invalid_token", error_description="The access token is invalid, expired or not for this server", """ else ""
                call.response.header(HttpHeaders.WWWAuthenticate, """Bearer ${error}resource_metadata="$metadataUrl"""")
                call.respondText(
                    """{"error":"${if (hadToken) "invalid_token" else "unauthorized"}"}""",
                    ContentType.Application.Json,
                    HttpStatusCode.Unauthorized,
                )
            }
        }
    }
}

private fun Route.protectedResourceMetadata(resource: String, issuer: String) {
    // encodeDefaults: the bearer method and the name are defaults, but belong in the document.
    val document = Json { encodeDefaults = true }.encodeToString(ProtectedResourceMetadata.serializer(), ProtectedResourceMetadata(resource, listOf(issuer)))
    // The path form first (RFC 9728); clients that don't follow the header's pointer also try the root.
    for (path in listOf("/.well-known/oauth-protected-resource/mcp", "/.well-known/oauth-protected-resource")) {
        get(path) { call.respondText(document, ContentType.Application.Json) }
    }
}

class AllowlistConfig {
    var allowedUsers: AllowedUsers = AllowedUsers.Only(emptySet())
}

/**
 * Lets through only users on the allowlist. It runs right after authentication
 * ([AuthenticationChecked]), when the token has been checked and the principal is known. A response
 * sent here ends the call, so the MCP handler never runs for someone else.
 */
private val Allowlist = createRouteScopedPlugin("McpAllowlist", ::AllowlistConfig) {
    val allowed = pluginConfig.allowedUsers
    on(AuthenticationChecked) { call ->
        // Without a principal, authentication has already answered 401.
        val principal = call.principal<JWTPrincipal>() ?: return@on
        val userId = principal.subject.orEmpty()
        if (!allowed.allows(userId, principal.payload.getClaim("email").asString())) {
            call.application.log.warn("/mcp refused for {}: not in ALLOWED_USERS", userId)
            call.respondText(
                """{"error":"forbidden","error_description":"This account may not use this server."}""",
                ContentType.Application.Json,
                HttpStatusCode.Forbidden,
            )
        }
    }
}
