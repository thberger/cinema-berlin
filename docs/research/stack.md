# Stack research: Phases 1, 7, 8, 10 (as of 2026-11-28)

Research only. Code blocks are documentation sketches, not project code. `[S#]` refers to the Sources list at the end.

## 0. Surprises and decisions

1. **MCP spec 2026-07-28 is current** [S12]. Streamable HTTP lost protocol sessions and the GET stream [S16], and Dynamic Client Registration (DCR) is deprecated in favour of Client ID Metadata Documents (CIMD) [S14]. **MCP Kotlin SDK 0.16.0 is still "legacy era"** (`initialize` handshake, latest version 2025-11-25) [S9]. Per a maintainer, 0.17.0 will let the *stateless* endpoint serve both eras [S11], and dual-era clients fall back to `initialize` [S16]. **Decision: stateless Streamable HTTP.**
2. **Auth is not built into the SDK's Ktor helpers.** `mcpStreamableHttp` and `mcpStatelessStreamableHttp` are `Application` extensions that call `routing { route(path) }` themselves, so they can't be nested inside `authenticate {}` [S7]. The official sample mounts `StreamableHttpServerTransport` by hand inside `authenticate {}` [S8]. §2 uses that pattern.
3. **DNS-rebinding protection is on by default and allows only localhost hosts** [S6, S7]. On Railway, pass the public host in `allowedHosts`, otherwise `/mcp` returns 403.
4. **The SDK needs `ContentNegotiation { json(McpJson) }`**, because the transport calls `call.respond(JSONRPCMessage)` [S7]. `McpJson` sets `explicitNulls=false`, `encodeDefaults=true` and `classDiscriminatorMode=NONE`, which breaks polymorphic DTOs [S9]. ContentNegotiation is a `RouteScopedPlugin` [S42], so install it per subtree: `/mcp` uses McpJson, `/api` uses the app's Json.
5. **Railway `railway.json` (Config as Code) is deprecated.** New services can't opt in, and the hard cutoff is 2027-01-01. Use `.railway/railway.ts` or dashboard settings instead [S29, S30].
6. **kaml is archived** (0.104.0, Nov 2025). The maintained fork is `io.heapy.kotaml:kotaml:0.113.0` [S39]. **Revised 2026-11-29:** Ktor 3.6.2 itself depends on kaml 0.79.0 (via ktor-server-routing-openapi → ktor-openapi-schema, pinned by the Ktor BOM). kotaml uses the same package `com.charleskorn.kaml`, so both ended up on the classpath with different snakeyaml-engine-kmp needs, and the first Railway deploy crashed with a `NoSuchFieldError`. The project now uses kaml 0.79.0, the version Ktor pulls in.
7. **logback 1.6.0 removed deprecated APIs.** logstash-logback-encoder 9.0 was built on logback 1.5.20 and moved to Jackson 3 and Java 17+ [S40], so pin **logback 1.5.38** unless 1.6.x is tested.
8. **WorkOS access tokens have no `email` claim by default** [S20]. Allow-list users by `sub` (`user_…`), or add email with a JWT template [S21].
9. **Kotest 6.2.7 pulls JUnit Platform 1.13.4** [S43]. Don't combine it with the JUnit 6 BOM; pick one test stack.

## 1. Versions (Maven Central `maven-metadata.xml`, Gradle versions API; stable only) [S1, S2]

| Component | Coordinates | Stable | Notes |
|---|---|---|---|
| Kotlin | org.jetbrains.kotlin:kotlin-gradle-plugin (+ plugin.serialization) | **2.4.21** | 2.5.0-RC2 exists (excluded) |
| Ktor | io.ktor:ktor-server-core | **3.6.2** (2026-11-25) | netty, cio, content-negotiation, auth, auth-jwt, call-logging, status-pages, cors, test-host, sse, sessions, client-core/cio/content-negotiation and serialization-kotlinx-json are all at 3.6.2 |
| Ktor OIDC (experimental) | io.ktor:ktor-server-auth-oidc | 3.6.2 | first published in 3.6.0 [S37] |
| Ktor Gradle plugin | io.ktor.plugin | 3.6.2 | optional (`buildFatJar`) |
| kotlinx-serialization-json | org.jetbrains.kotlinx | **1.13.0** | skip 1.12.0 (exception change was rolled back) [S41] |
| kotlinx-datetime | org.jetbrains.kotlinx | **0.8.0** | `Instant`/`Clock` now come from `kotlin.time` [S41] |
| kotlinx-coroutines-core | org.jetbrains.kotlinx | **1.11.0** | |
| Jsoup / Ksoup | org.jsoup:jsoup / com.fleeksoft.ksoup:ksoup | **1.24.1** / 0.2.6 | JVM-only, so Jsoup. Ksoup's last release was Feb 2026 |
| MCP Kotlin SDK | io.modelcontextprotocol:kotlin-sdk-server (also -core, -client, kotlin-sdk umbrella, kotlin-sdk-testing) | **0.16.0** (2026-10-27) | depend on `kotlin-sdk-server` only |
| logback-classic | ch.qos.logback | 1.6.8 latest, **1.5.38** pinned | see §0.7 |
| logstash-logback-encoder | net.logstash.logback | **9.0** | |
| Koin | io.insert-koin:koin-ktor, koin-logger-slf4j | **4.2.2** | built on Ktor 3.4.0 + ktor-server-di. Ktor's own `ktor-server-di` 3.6.2 is an alternative |
| Caffeine | com.github.ben-manes.caffeine:caffeine | **3.3.1** | |
| YAML | io.heapy.kotaml:kotaml | **0.113.0** | alternatives: ktor-server-config-yaml 3.6.2, tools.jackson jackson-dataformat-yaml 3.3.0 |
| JUnit | org.junit:junit-bom / junit-jupiter | **6.1.3** | add `testRuntimeOnly("org.junit.platform:junit-platform-launcher")` [S44] |
| Kotest / MockK | io.kotest:kotest-runner-junit5 / io.mockk:mockk | **6.2.7** / **1.14.12** | |
| jwks-rsa / java-jwt | com.auth0 | **0.24.2 / 4.6.2** | already transitive via ktor-server-auth-jwt 3.6.2, so don't declare them |
| WorkOS SDK (optional) | com.workos:workos | **7.7.0** | official Kotlin/JVM SDK [S24] |
| Gradle wrapper / foojay | services.gradle.org / settings plugin | **9.9.3** (2026-11-27) / **1.0.0** | |

**Compatibility:**

- **JDK 25 running Gradle, targeting 21:** OK. Gradle supports Java 25 for running and as a toolchain from 9.1.0, and Gradle 9.x runs on JVM 17–27 [S3]. The Kotlin compiler runs on the daemon JDK, and `jvmToolchain(21)` sets `-jdk-home` and `jvmTarget` [S4]. `-jvm-target` accepts 1.8 to 26 [S5]. Foojay downloads JDK 21 if it is missing.
- **KGP vs Gradle:** KGP 2.4.20–2.4.21 is *fully* supported on Gradle 7.6.3–9.7.0, and newer Gradle "may" warn [S4]. Gradle 9.9 embeds Kotlin 2.4.21 and is tested with KGP up to 2.5.0-Beta1 [S3]. Use 9.9.3, or 9.7.1 if warnings appear.
- **Ktor version under the MCP SDK:** kotlin-sdk-server 0.16.0 is built on **Ktor 3.5.2** [S10]:
  - compile scope: ktor-server-core, ktor-server-sse;
  - runtime scope: content-negotiation, websockets, serialization-kotlinx-json, kotlin-logging 8.0.4;
  - kotlinx-serialization 1.11.0, coroutines 1.11.0, stdlib 2.4.21.
- **Resolution:** Gradle resolves to Ktor 3.6.2 and serialization 1.13.0, and the SDK's own samples run on Ktor BOM 3.6.0, so no conflict is expected [S6]. Declare content-negotiation and serialization-kotlinx-json yourself, since the SDK only has them at runtime scope. The SDK needs Java 11+ [S11] and compiles with Kotlin API 2.2 [S6].

### `gradle/libs.versions.toml` draft (documentation)

```toml
[versions]
kotlin = "2.4.21"
ktor = "3.6.2"
kotlinx-serialization = "1.13.0"
kotlinx-coroutines = "1.11.0"
kotlinx-datetime = "0.8.0"
mcp = "0.16.0"
jsoup = "1.24.1"
logback = "1.5.38"          # 1.6.8 is latest; logstash-encoder 9.0 built against 1.5.20
logstash-encoder = "9.0"
koin = "4.2.2"
caffeine = "3.3.1"
kotaml = "0.113.0"          # maintained fork of archived kaml
workos = "7.7.0"            # optional: web-UI login only
junit = "6.1.3"
mockk = "1.14.12"
kotest = "6.2.7"            # alternative to junit; don't combine with the junit 6 BOM

[libraries]
ktor-server-core = { module = "io.ktor:ktor-server-core", version.ref = "ktor" }
ktor-server-netty = { module = "io.ktor:ktor-server-netty", version.ref = "ktor" }
ktor-server-content-negotiation = { module = "io.ktor:ktor-server-content-negotiation", version.ref = "ktor" }
ktor-server-auth = { module = "io.ktor:ktor-server-auth", version.ref = "ktor" }
ktor-server-auth-jwt = { module = "io.ktor:ktor-server-auth-jwt", version.ref = "ktor" }
ktor-server-sessions = { module = "io.ktor:ktor-server-sessions", version.ref = "ktor" }
ktor-server-call-logging = { module = "io.ktor:ktor-server-call-logging", version.ref = "ktor" }
ktor-server-status-pages = { module = "io.ktor:ktor-server-status-pages", version.ref = "ktor" }
ktor-server-cors = { module = "io.ktor:ktor-server-cors", version.ref = "ktor" }
ktor-server-test-host = { module = "io.ktor:ktor-server-test-host", version.ref = "ktor" }
ktor-client-core = { module = "io.ktor:ktor-client-core", version.ref = "ktor" }
ktor-client-cio = { module = "io.ktor:ktor-client-cio", version.ref = "ktor" }
ktor-client-content-negotiation = { module = "io.ktor:ktor-client-content-negotiation", version.ref = "ktor" }
ktor-serialization-kotlinx-json = { module = "io.ktor:ktor-serialization-kotlinx-json", version.ref = "ktor" }
kotlinx-serialization-json = { module = "org.jetbrains.kotlinx:kotlinx-serialization-json", version.ref = "kotlinx-serialization" }
kotlinx-coroutines-core = { module = "org.jetbrains.kotlinx:kotlinx-coroutines-core", version.ref = "kotlinx-coroutines" }
kotlinx-datetime = { module = "org.jetbrains.kotlinx:kotlinx-datetime", version.ref = "kotlinx-datetime" }
mcp-kotlin-server = { module = "io.modelcontextprotocol:kotlin-sdk-server", version.ref = "mcp" }
jsoup = { module = "org.jsoup:jsoup", version.ref = "jsoup" }
logback-classic = { module = "ch.qos.logback:logback-classic", version.ref = "logback" }
logstash-logback-encoder = { module = "net.logstash.logback:logstash-logback-encoder", version.ref = "logstash-encoder" }
koin-ktor = { module = "io.insert-koin:koin-ktor", version.ref = "koin" }
koin-logger-slf4j = { module = "io.insert-koin:koin-logger-slf4j", version.ref = "koin" }
caffeine = { module = "com.github.ben-manes.caffeine:caffeine", version.ref = "caffeine" }
kotaml = { module = "io.heapy.kotaml:kotaml", version.ref = "kotaml" }
workos = { module = "com.workos:workos", version.ref = "workos" }
junit-bom = { module = "org.junit:junit-bom", version.ref = "junit" }
junit-jupiter = { module = "org.junit.jupiter:junit-jupiter" }
junit-platform-launcher = { module = "org.junit.platform:junit-platform-launcher" }
mockk = { module = "io.mockk:mockk", version.ref = "mockk" }
kotest-runner-junit5 = { module = "io.kotest:kotest-runner-junit5", version.ref = "kotest" }
kotest-assertions-core = { module = "io.kotest:kotest-assertions-core", version.ref = "kotest" }

[plugins]
kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }
kotlin-serialization = { id = "org.jetbrains.kotlin.plugin.serialization", version.ref = "kotlin" }
ktor = { id = "io.ktor.plugin", version.ref = "ktor" }   # optional
# settings.gradle.kts (catalog unavailable there): id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
# gradle/wrapper/gradle-wrapper.properties: distributionUrl=https\://services.gradle.org/distributions/gradle-9.9.3-bin.zip
```

## 2. MCP Kotlin SDK 0.16.0: Streamable HTTP in Ktor

**Ktor entry points**, all in package `io.modelcontextprotocol.kotlin.sdk.server` [S6, S7, S9]:

| API | Mode | Behaviour |
|---|---|---|
| `Application.mcpStreamableHttp(path = "/mcp", enableDnsRebindingProtection = true, allowedHosts, allowedOrigins, eventStore, sseHeartbeatConfig, sessionIdleTimeout = 30.minutes, maxSessions = 10_000) { Server }` | stateful | GET (SSE), POST and DELETE. Auto-installs `SSE` and `ContentNegotiation { json(McpJson) }` (warns if already installed). In-memory sessions: idle returns 404, over the cap returns 503 (new in 0.16.0). `GET /mcp` without a session returns 400, so health checks need another route |
| `Application.mcpStatelessStreamableHttp(path, enableDnsRebindingProtection, allowedHosts, allowedOrigins) { Server }` | stateless | POST only; GET/DELETE return 405. JSON responses. Fresh transport and session per POST, closed afterwards |
| `Application.mcp {}` / `Route.mcp {}` | SSE | deprecated in 0.16.0 |

- **Removed (`ERROR` level) in 0.16.0:** the no-arg `StreamableHttpServerTransport()` and `Configuration.enableDnsRebindingProtection`. Use `install(DnsRebindingProtection) { allowedHosts = …; allowedOrigins = … }` instead.
- **Hand-mount API (public)** [S8]: `StreamableHttpServerTransport(StreamableHttpServerTransport.Configuration(enableJsonResponse = true))`, then `.setSessionIdGenerator(null)` (stateless), `server.createSession(transport)`, `transport.handleRequest(null, call)`, `session.close()`.
- **Tools** [S9]: `server.addTool(name, description, inputSchema = ToolSchema(properties: JsonObject, required: List<String>), title?, outputSchema?, toolAnnotations?) { req -> CallToolResult(content = listOf(TextContent(text))) }`. The handler is `suspend ClientConnection.(CallToolRequest) -> CallToolResult`. Since 0.15.0, duplicate names throw and handlers may run concurrently [S6].
- **Experimental or changing:** `@ExperimentalMcpApi` covers the SEP-2575 discovery types [S6]. Milestones [S11]:
  - 0.17.0: 2026-07-28 wire format; 0.18.0: "user identity in handlers";
  - 0.20.0: Ktor integration moves to a new `kotlin-sdk-server-ktor` artifact and SSE is removed; 0.25.0: a `kotlin-sdk-auth` module.
  - Every minor release has breaking changes, so pin the exact version.

### Sketch: stateless `/mcp` behind Ktor `authenticate {}` (imports checked against 0.16.0 / Ktor 3.6.2 sources; not compiled)

```kotlin
import com.auth0.jwk.JwkProviderBuilder
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.auth.principal
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.modelcontextprotocol.kotlin.sdk.server.DnsRebindingProtection
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.StreamableHttpServerTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.URI
import java.util.concurrent.TimeUnit

fun Application.mcpModule(baseUrl: String, authkitDomain: String, allowed: Set<String>) {
    val resource = "$baseUrl/mcp"                     // == WorkOS Resource Indicator == URL entered in Claude
    val prmUrl = "$baseUrl/.well-known/oauth-protected-resource/mcp"
    val issuer = "https://$authkitDomain"
    // NOT JwkProviderBuilder(issuer): that variant appends /.well-known/jwks.json
    val jwks = JwkProviderBuilder(URI("$issuer/oauth2/jwks").toURL())
        .cached(10, 24, TimeUnit.HOURS).rateLimited(10, 1, TimeUnit.MINUTES).build()
    install(Authentication) {
        jwt("mcp") {
            verifier(jwks, issuer) { withAudience(resource); acceptLeeway(30) }
            validate { c -> if (c.payload.getClaim("sub_profile").asString() == "ai_agent") null else JWTPrincipal(c.payload) }
            challenge { _, _ ->                       // missing / invalid / expired token → 401 + discovery pointer
                call.response.header(HttpHeaders.WWWAuthenticate, """Bearer resource_metadata="$prmUrl"""")
                call.respond(HttpStatusCode.Unauthorized)
            }
        }
    }
    val prm = """{"resource":"$resource","authorization_servers":["$issuer"],"bearer_methods_supported":["header"],"resource_name":"Cinema Berlin"}"""
    routing {
        get("/.well-known/oauth-protected-resource/mcp") { call.respondText(prm, ContentType.Application.Json) }
        get("/.well-known/oauth-protected-resource") { call.respondText(prm, ContentType.Application.Json) } // fallback
        authenticate("mcp") {
            route("/mcp") {
                install(ContentNegotiation) { json(McpJson) } // route-scoped
                install(DnsRebindingProtection) { allowedHosts = listOf(URI(baseUrl).host) }
                post {
                    val sub = call.principal<JWTPrincipal>()?.subject
                    if (sub == null || sub !in allowed) return@post call.respond(HttpStatusCode.Forbidden) // terminal, no re-auth loop
                    val transport = StreamableHttpServerTransport(StreamableHttpServerTransport.Configuration(enableJsonResponse = true))
                        .also { it.setSessionIdGenerator(null) }
                    val session = buildServer().createSession(transport)
                    try { transport.handleRequest(null, call) } finally { session.close() }
                }
                get { call.response.header(HttpHeaders.Allow, "POST"); call.respond(HttpStatusCode.MethodNotAllowed) }
                delete { call.response.header(HttpHeaders.Allow, "POST"); call.respond(HttpStatusCode.MethodNotAllowed) }
            }
        }
    }
}

fun buildServer(): Server = Server(
    Implementation(name = "cinema-berlin", version = "0.1.0"),
    ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
).apply {
    addTool(
        name = "list_showtimes",
        description = "List Berlin cinema showtimes for a date (YYYY-MM-DD)",
        inputSchema = ToolSchema(
            properties = buildJsonObject { putJsonObject("date") { put("type", "string"); put("description", "ISO date") } },
            required = listOf("date"),
        ),
    ) { req -> CallToolResult(content = listOf(TextContent(text = "Showtimes for ${req.arguments?.get("date")?.jsonPrimitive?.content}"))) }
}
```

**Alternative without `authenticate`:** `mcpStatelessStreamableHttp(path = "/mcp", allowedHosts = listOf(host)) { … }` plus an app plugin (`createApplicationPlugin { onCall { … } }`) that checks the bearer token on `/mcp*`. The factory block receives `RoutingContext`, so it can read `call` [S7].

**Engine and CORS:** Netty and CIO both work (0.11.1 fixed a Netty SSE crash) [S6]. CORS is only needed for browser clients such as MCP Inspector [S9].

## 3. MCP authorization spec 2026-07-28: the server as OAuth resource server

- **Protected Resource Metadata (RFC 9728)** is required, with at least one `authorization_servers` entry [S13]. Fields [S17]:
  - **required:** `resource`;
  - **recommended:** `scopes_supported`, `resource_name`;
  - **optional:** `authorization_servers`, `jwks_uri`, `bearer_methods_supported`, `resource_signing_alg_values_supported`, `resource_documentation`, `resource_policy_uri`, `resource_tos_uri`, `tls_client_certificate_bound_access_tokens`, `authorization_details_types_supported`, `dpop_*`, `signed_metadata`.
- **Metadata URL:** for `https://host/mcp` it is `https://host/.well-known/oauth-protected-resource/mcp` (path insertion, §3.1), and `resource` MUST be identical to the resource identifier (§3.3) [S17]. The server MUST either send `resource_metadata` in `WWW-Authenticate` on 401 or serve the well-known URI. Clients try the header, then the path-suffixed URI, then root [S13].
- **401 response:** `WWW-Authenticate: Bearer resource_metadata="…", scope="…"`. `scope` is a SHOULD and clients treat it as authoritative; without it they use `scopes_supported` or omit scope. Don't advertise `offline_access` [S12].
- **Status codes:** 401 for a missing, invalid or expired token; **403** for insufficient scope or permissions; 400 for a malformed request. Step-up is a `403` + `Bearer error="insufficient_scope", scope="…", resource_metadata="…", error_description="…"`, listing all required scopes in one challenge [S12].
- **Audience (RFC 8707):** clients MUST send `resource` (canonical URI: no fragment, preferably no trailing slash) on both the authorize and token requests. The server MUST check the audience and answer 401 otherwise [S12, S15].
- **Token passthrough:** the server MUST NOT accept or forward other tokens; upstream calls use separate tokens. Tokens never go in the query string [S12, S15].
- **Client registration:**
  - Priority: pre-registered, then CIMD (if the authorization server advertises `client_id_metadata_document_supported: true`), then DCR (`registration_endpoint`). DCR is deprecated but kept for at least 12 months [S14].
  - With CIMD, `client_id` is an HTTPS URL to JSON containing `client_id`, `client_name` and `redirect_uris` [S14].
  - Clients must use PKCE S256, check `code_challenge_methods_supported`, and validate RFC 9207 `iss` [S12, S15].

## 4. WorkOS AuthKit for MCP [S18]

| Item | Value |
|---|---|
| Issuer (`iss`) | `https://<authkit_domain>`, e.g. `https://youthful-ginger-43.authkit.app` (Dashboard → **Domains**; custom domains are Production-only and paid) [S18, S22] |
| JWKS | `https://<authkit_domain>/oauth2/jwks` [S18, S19] |
| Authorization server metadata | `https://<authkit_domain>/.well-known/oauth-authorization-server`. Lists `/oauth2/authorize`, `/oauth2/token`, `/oauth2/register`, `/oauth2/introspection`, `code_challenge_methods_supported: ["S256"]`, `authorization_response_iss_parameter_supported: true`, scopes `email offline_access openid profile`, and auth methods `none client_secret_post client_secret_basic` [S18] |
| `aud` | = the requested `resource` (a configured **Resource Indicator**). With **no** indicator configured, `aud` is the environment **client ID** and `resource` is ignored. A *default* indicator covers CIMD/DCR clients that omit `resource`; wildcards put the concrete URI in `aud` [S18] |
| Claims | `sub` (`user_…`), `sid`, `iss`, `client_id`, `org_id`, `role`, `permissions`, `exp`, `iat`, `auth_time` [S20]; plus `jti`, and `act` after a token exchange [S18]. **No email** unless a JWT Template adds one (Authentication → Features), e.g. `{"urn:cinema-berlin:email": {{ user.email }}}`. Reserved keys: iss, sub, exp, iat, nbf, jti, act. One template per environment, and it applies to MCP CIMD/DCR tokens [S21]. Otherwise look the user up by `sub` with the User Management API (needs an API key) |
| Verification | check `iss`, check `aud` = resource, and reject `sub_profile == "ai_agent"` [S18] |
| Lifetimes | access token **5 min** default (AuthKit app → Sessions tab). `offline_access` yields a refresh token; CIMD clients are public and their refresh tokens rotate. Revoking AuthKit sessions does not revoke Connect grants [S18] |

**Owner dashboard steps:**

1. Pick an environment (Staging is free) and copy the AuthKit domain from **Domains** [S22].
2. **Connect → Configuration**: enable **Client ID Metadata Document** (off by default) and **Dynamic Client Registration** (fallback) [S18].
3. Add the Resource Indicator `https://<PUBLIC_HOST>/mcp`. It must exactly match the PRM `resource` and the Claude URL. Then "…" → **Set as default** [S18].
4. *(Optional)* Add a JWT Template with an email claim [S21].
5. Check with `curl https://<domain>/.well-known/oauth-authorization-server | jq`. Expect `client_id_metadata_document_supported: true`, `"none"` in the auth methods, and S256.
6. *(Web UI later)* Applications → app → **Redirects** → add `<PUBLIC_BASE_URL>/auth/callback` [S23]. Copy the client ID and API key from Developer → API Keys [S18].

Inference: if public sign-up is on, any AuthKit user can get a valid token, so the `ALLOWED_USERS` check is mandatory.

**Environment variables:**

- `PORT` (injected by Railway).
- `PUBLIC_BASE_URL`: `https://<app>.up.railway.app`, no trailing slash. The MCP resource is `$PUBLIC_BASE_URL/mcp`.
- `WORKOS_AUTHKIT_DOMAIN`: host only.
- `ALLOWED_USERS`: comma-separated `user_…` IDs (emails only with the JWT template).
- Web UI only: `WORKOS_CLIENT_ID`, `WORKOS_API_KEY` (secret), `SESSION_ENCRYPT_KEY` / `SESSION_SIGN_KEY` (hex).
- Optional: `LOG_FORMAT`, `JAVA_TOOL_OPTIONS`.

**Kotlin/Java guidance:**

- WorkOS's MCP docs show JS only (`jose`). The Ktor equivalent is `verifier(jwkProvider, issuer) { withAudience(..) }` [S36].
- The official JVM SDK is `com.workos:workos` [S24].
- For clients that skip PRM, WorkOS suggests proxying `/.well-known/oauth-authorization-server` to AuthKit [S18].

**Web UI login later (stable APIs)** [S23]:

1. `/login` redirects to `https://api.workos.com/user_management/authorize?response_type=code&client_id=…&redirect_uri=…&provider=authkit&state=…`.
2. `/auth/callback` POSTs to `https://api.workos.com/user_management/authenticate` with `{client_id, client_secret: WORKOS_API_KEY, grant_type: "authorization_code", code}` (SDK: `authenticateWithCode`). The response carries `user.email`.
3. Check `ALLOWED_USERS`, then set an encrypted Ktor `Sessions` cookie (HttpOnly, Secure, SameSite=Lax).
4. Protect routes with `authenticate("web") { session<UserSession> { challenge { call.respondRedirect("/login") } } }`.

**Experimental shortcut:** Ktor 3.6 `install(Oidc)` + `identityProvider("workos") { issuer = "https://<authkit_domain>"; oauth { clientId; clientSecret } }`. It creates `/oidc/{name}/login` and `/callback`, keeps sessions in memory by default (lost on redeploy), and needs `@OptIn(ExperimentalKtorApi::class)` plus context parameters [S37].

## 5. Claude custom connectors [S25–S28]

- **Adding the connector:**
  - Free/Pro/Max/Ultra: `claude.ai/customize/connectors` → **Add → Add custom connector**. Enter a name and `https://<host>/mcp`. The Free plan allows one custom connector.
  - Team/Enterprise: an Owner adds it in **Organization settings → Connectors**.
  - Pick "Sign in when needed" + **"Use Claude's published identity"** (CIMD). Leave Advanced → Transport alone; a URL ending in `/sse` would select the legacy transport [S26].
- **Callback URLs:**
  - Hosted surfaces (web, Desktop, mobile, Cowork): `https://claude.ai/api/mcp/auth_callback`.
  - Claude Code: loopback `http://localhost:<port>/callback` or `127.0.0.1`, any port. Its CIMD is at `https://claude.ai/oauth/claude-code-client-metadata` [S25].
  - Inference: with CIMD or DCR, no manual redirect registration is needed in WorkOS [S14].
- **DCR or CIMD?** Claude supports both. It picks CIMD only if the authorization server metadata has `client_id_metadata_document_supported: true` **and** `"none"` in `token_endpoint_auth_methods_supported`; otherwise it uses DCR [S25, S28]. AuthKit lists `"none"`, so enabling CIMD is enough.
- **Server requirements:**
  - Answer with a `401` carrying `WWW-Authenticate: Bearer resource_metadata=…` (ignored on a 200). The PRM `resource` must **exactly** equal the entered URL, path included. The authorization server metadata must be reachable. Without the header, Claude probes `/.well-known/oauth-protected-resource/<path>`, then root [S25].
  - PKCE S256 is always used. Claude adds `offline_access` when the authorization server lists it, and refreshes on 401 or up to 5 minutes before expiry [S25].
  - A 403 without `insufficient_scope` is a terminal error. `isError` inside an HTTP 200 never triggers sign-in [S28].
  - Timeouts: 10 s for discovery, registration and token endpoints; 30 s for refresh. Egress comes from `160.79.104.0/21` [S25].
  - Use Streamable HTTP. Tool results are capped at ~150k characters, and tool calls time out after 240 s on claude.ai/Desktop [S27].

## 6. Railway [S29–S35]

- **Dockerfile:** a root `Dockerfile` is used automatically; `RAILWAY_DOCKERFILE_PATH` overrides the location. Build-time variables need `ARG`. Cache mounts must be written `--mount=type=cache,id=s/<service id>-<target path>,target=<target path>` with a literal service ID [S31].
- **PORT:** Railway injects it. Bind `0.0.0.0` with `embeddedServer(Netty, port = System.getenv("PORT")?.toInt() ?: 8080, host = "0.0.0.0")` or `port = ${?PORT}` in the config [S32, S34]. Generate the public domain under Settings → Networking [S34].
- **Healthcheck:** set a path in service settings, e.g. `/health` (never `/mcp`). Any 2xx passes. The default timeout is **300 s** (`RAILWAY_HEALTHCHECK_TIMEOUT_SEC`). Requests come from host `healthcheck.railway.app`, so allow it if you filter hosts. It runs at deploy time only [S32].
- **Restart policy:** `ON_FAILURE` (default, max 10), `ALWAYS` or `NEVER`. The Free plan has no `ALWAYS` [S33].
- **`railway.json` (deprecated, see §0.5)** [S29]:
  - schema `https://railway.com/railway.schema.json`;
  - `build`: `builder` (`RAILPACK` default or `DOCKERFILE`), `dockerfilePath`, `watchPatterns`, `buildCommand`;
  - `deploy`: `startCommand`, `preDeployCommand`, `healthcheckPath`, `healthcheckTimeout`, `restartPolicyType`, `restartPolicyMaxRetries`, `cronSchedule`, `overlapSeconds`, `drainingSeconds`, `multiRegionConfig`.
- **Replacement: `.railway/railway.ts`** (`npm install railway`, `railway config init|plan|apply`), e.g. `service("cinema-berlin", { healthcheck: "/health", healthcheckTimeout: 60 })`. No restart-policy field is documented [S30]. **Simplest for one service:** a Dockerfile plus dashboard settings.

**Base images** [S35]:

- **Runtime:** **`eclipse-temurin:21-jre-noble`** (recommended: glibc, Temurin 21.0.13.1, ~106 MB compressed). Alternatives: `eclipse-temurin:21-jre-alpine` (~77 MB, musl) or `gcr.io/distroless/java21-debian13:nonroot` (no shell, harder to debug).
- **Build stage:** `eclipse-temurin:21-jdk-noble`. The JDK 21 toolchain is already there, so foojay downloads nothing.

```dockerfile
# syntax=docker/dockerfile:1
FROM eclipse-temurin:21-jdk-noble AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle/ gradle/
# Dependency layer stays cached until the build files change.
# Optional Railway cache: RUN --mount=type=cache,id=s/<SERVICE_ID>-/root/.gradle,target=/root/.gradle ./gradlew ...
RUN ./gradlew --no-daemon dependencies > /dev/null
COPY src/ src/
# installDist output dir = Gradle project name ("cinema-berlin" assumed)
RUN ./gradlew --no-daemon installDist -x test \
 && mkdir -p /out/app && mv build/install/cinema-berlin/lib/cinema-berlin*.jar /out/app/ \
 && mv build/install/cinema-berlin/lib /out/deps

FROM eclipse-temurin:21-jre-noble
RUN useradd --system --uid 10001 app
WORKDIR /app
# Third-party jars first (rarely change → cached layer), then the small app jar.
COPY --from=build /out/deps/ /app/lib/
COPY --from=build /out/app/ /app/lib/
USER app
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
# Exec form so SIGTERM reaches the JVM; the java launcher expands the lib/* wildcard.
ENTRYPOINT ["java", "-cp", "/app/lib/*", "de.cinemaberlin.ApplicationKt"]
```

## Sources

- S1 Maven Central `https://repo1.maven.org/maven2/<group>/<artifact>/maven-metadata.xml` (e.g. [ktor-server-core](https://repo1.maven.org/maven2/io/ktor/ktor-server-core/maven-metadata.xml)) and Gradle plugin portal `https://plugins.gradle.org/m2/…` (foojay, io.ktor.plugin)
- S2 https://services.gradle.org/versions/current · S3 https://docs.gradle.org/current/userguide/compatibility.html · S4 https://kotlinlang.org/docs/gradle-configure-project.html · S5 https://kotlinlang.org/docs/compiler-reference.html
- S6 https://github.com/modelcontextprotocol/kotlin-sdk/releases (0.16.0, 0.15.0, 0.14.0, 0.13.0, 0.11.1)
- S7–S9: kotlin-sdk at tag 0.16.0, under `https://github.com/modelcontextprotocol/kotlin-sdk/blob/0.16.0/`
  - S7 `kotlin-sdk-server/src/commonMain/kotlin/io/modelcontextprotocol/kotlin/sdk/server/KtorServer.kt` (+ `StreamableHttpServerTransport.kt`, `KtorServerHelpers.kt`, `HostValidation.kt`)
  - S8 `samples/simple-streamable-server/src/main/kotlin/io/modelcontextprotocol/sample/server/server.kt`
  - S9 `README.md` (+ `kotlin-sdk-core/src/commonMain/kotlin/io/modelcontextprotocol/kotlin/sdk/types/{common,jsonUtils,tools}.kt`)
- S10 https://repo1.maven.org/maven2/io/modelcontextprotocol/kotlin-sdk-server-jvm/0.16.0/kotlin-sdk-server-jvm-0.16.0.pom · S11 https://github.com/modelcontextprotocol/kotlin-sdk/milestones · https://github.com/modelcontextprotocol/kotlin-sdk/issues/1147
- S12–S16: MCP spec 2026-07-28, under `https://modelcontextprotocol.io/specification/2026-07-28/basic/`
  - S12 `authorization` · S13 `authorization/authorization-server-discovery` · S14 `authorization/client-registration`
  - S15 `authorization/security-considerations` · S16 `transports/streamable-http`
- S17 https://www.rfc-editor.org/rfc/rfc9728.html · S18 https://workos.com/docs/authkit/mcp (raw `.md`) · S19 https://workos.com/docs/authkit/connect/oauth/verifying-tokens
- S20 https://workos.com/docs/authkit/sessions · S21 https://workos.com/docs/authkit/jwt-templates · S22 https://workos.com/docs/custom-domains/authkit
- S23 https://workos.com/docs/reference/authkit/authentication/get-authorization-url · https://workos.com/docs/reference/authkit/authentication/code · S24 https://github.com/workos/workos-kotlin
- S25–S28: Claude docs under `https://claude.com/docs/connectors/`: S25 `building/authentication` · S26 `custom` · S27 `building` · S28 `building/lazy-authentication`
- S29–S34: Railway docs under `https://docs.railway.com/`: S29 `config-as-code` · S30 `infrastructure-as-code` (+ `/reference`) · S31 `builds/dockerfiles` · S32 `deployments/healthchecks` · S33 `deployments/restart-policy` · S34 `guides/ktor`
- S35 https://hub.docker.com/_/eclipse-temurin · https://github.com/GoogleContainerTools/distroless
- S36 https://ktor.io/docs/server-jwt.html · https://github.com/ktorio/ktor/blob/3.6.2/ktor-server/ktor-server-plugins/ktor-server-auth-jwt/jvm/src/io/ktor/server/auth/jwt/JWTAuth.kt
- S37 https://ktor.io/docs/server-oidc-browser-login.html · S38 https://github.com/ktorio/ktor/releases/tag/3.6.2 · S39 https://github.com/charleskorn/kaml · https://github.com/heapy/kotaml
- S40 https://github.com/logfellow/logstash-logback-encoder/releases/tag/logstash-logback-encoder-9.0 · https://logback.qos.ch/news.html
- S41 https://github.com/Kotlin/kotlinx.serialization/releases/tag/v1.13.0 · https://github.com/Kotlin/kotlinx-datetime/releases/tag/v0.8.0
- S42 https://github.com/ktorio/ktor/blob/3.6.2/ktor-server/ktor-server-plugins/ktor-server-content-negotiation/common/src/io/ktor/server/plugins/contentnegotiation/ContentNegotiation.kt
- S43 https://repo1.maven.org/maven2/io/kotest/kotest-runner-junit5-jvm/6.2.7/kotest-runner-junit5-jvm-6.2.7.pom · S44 https://docs.gradle.org/current/userguide/java_testing.html
