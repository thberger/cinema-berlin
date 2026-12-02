package berlin.cinema

import berlin.cinema.api.apiRoutes
import berlin.cinema.api.healthRoutes
import berlin.cinema.api.installCompression
import berlin.cinema.api.webUi
import berlin.cinema.auth.installMcp
import berlin.cinema.auth.mayRefresh
import berlin.cinema.auth.webLogin
import berlin.cinema.auth.workOsHttpClient
import berlin.cinema.auth.workOsJwks
import berlin.cinema.config.AppConfig
import berlin.cinema.config.CinemaCatalogLoader
import berlin.cinema.config.GenreRulesLoader
import berlin.cinema.config.McpAuthConfig
import berlin.cinema.config.WebAuthConfig
import berlin.cinema.domain.CinemaCatalog
import berlin.cinema.mcp.CinemaTools
import berlin.cinema.mcp.mcpEndpoint
import berlin.cinema.service.GenreRules
import berlin.cinema.service.RefreshService
import berlin.cinema.service.RefreshTrigger
import berlin.cinema.service.Refresher
import berlin.cinema.service.ShowtimeSearch
import berlin.cinema.service.SnapshotStore
import berlin.cinema.service.Sources
import berlin.cinema.service.lastPlannedRun
import berlin.cinema.service.launchPlannedRefreshes
import berlin.cinema.sources.PoliteHttpConfig
import berlin.cinema.sources.politeHttpClient
import com.auth0.jwk.JwkProvider
import io.ktor.client.HttpClient
import io.ktor.http.HttpHeaders
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.callid.CallId
import io.ktor.server.plugins.callid.callIdMdc
import io.ktor.server.plugins.callid.generate
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import org.slf4j.event.Level
import java.nio.file.Path
import kotlin.time.Clock

/**
 * Entry point. It reads the configuration once, then starts Netty.
 *
 * A top-level `main` needs no `object` or `static` wrapper. Kotlin compiles it to the
 * class `ApplicationKt`, which is what `application.mainClass` in build.gradle.kts points to.
 */
fun main() {
    val config = AppConfig.fromEnv()
    embeddedServer(Netty, port = config.port, host = "0.0.0.0") { module(config) }
        .start(wait = true)
}

/**
 * Production wiring: the real catalog, the shared polite HTTP client and the real adapters.
 * Everything else is in the other [module], which tests call with fake sources.
 */
fun Application.module(config: AppConfig) {
    val catalog = CinemaCatalogLoader.loadDefault()
    val http = politeHttpClient(PoliteHttpConfig(contact = config.sourceContact))
    // The client owns connection pools and threads; close it when the server stops.
    monitor.subscribe(ApplicationStopped) { http.close() }
    if (config.sourceContact == null) {
        log.warn("SOURCE_CONTACT is not set: the User-Agent sent to the cinema sites has no contact address")
    }
    module(config, catalog, Sources.production(http, catalog))
}

/**
 * Wires the whole application for the given [sources]: plugins, the refresh, the search and the routes.
 *
 * It is an extension function on [Application] rather than a class with an `init` method,
 * so `main` and tests (`testApplication { application { module(config, catalog, fakes) } }`) call
 * the same code. Dependencies come in as parameters, which keeps this plain constructor injection
 * with no DI container.
 */
fun Application.module(
    config: AppConfig,
    catalog: CinemaCatalog,
    sources: Sources,
    clock: Clock = Clock.System,
    // Loaded here, at startup, so a broken genre-rules.yaml stops the start instead of the first search.
    genreRules: GenreRules = GenreRulesLoader.loadDefault(),
    // Where the keys that sign MCP access tokens come from; tests pass their own.
    jwks: (McpAuthConfig.WorkOs) -> JwkProvider = ::workOsJwks,
    // The client that talks to WorkOS during a web sign-in; tests pass one that answers from memory.
    workOsHttp: () -> HttpClient = ::workOsHttpClient,
): RefreshService {
    install(CallId) {
        // Reuse an incoming X-Request-Id or create one, and echo it back in the response.
        header(HttpHeaders.XRequestId)
        generate(length = 16, dictionary = "0123456789abcdef")
        verify { it.isNotBlank() }
    }
    install(CallLogging) {
        level = Level.INFO
        // Puts the request ID into the logging MDC, so every log line of a request carries it.
        callIdMdc("callId")
        // No ANSI colour codes: they would end up as garbage inside JSON log lines.
        disableDefaultColors()
    }
    installCompression()

    // A child of the application's coroutine scope, so stopping the server cancels every refresh.
    // SupervisorJob: one failed coroutine doesn't cancel its siblings. Dispatchers.Default, because
    // parsing pages is CPU work that shouldn't run on Netty's request threads.
    val refreshScope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext.job) + Dispatchers.Default + CoroutineName("refresh"))
    val store = config.dataDir?.let { SnapshotStore(Path.of(it)) }
    if (store == null) log.info("No DATA_DIR and no Railway volume: the showtimes are kept in memory only")
    val refresh = RefreshService(Refresher(sources, catalog)::fetch, catalog, clock, refreshScope, config.refreshCooldown, store)
    // With saved showtimes that are still current, a restart costs the sources nothing.
    val isCurrent = refresh.restore(lastPlannedRun = lastPlannedRun(clock.now(), config.refreshAt))
    if (config.refreshOnStartup && !isCurrent) {
        refreshScope.launch { refresh.refresh(RefreshTrigger.STARTUP) }
    }
    refreshScope.launchPlannedRefreshes(refresh, config.refreshAt, clock)

    val search = ShowtimeSearch(catalog, genreRules, clock)
    val tools = CinemaTools(refresh, search, catalog, clock, config.refreshAt)

    routing {
        healthRoutes()
        webLogin(config, clock, workOsHttp) {
            apiRoutes(refresh, search, catalog, clock, config.refreshAt, mayRefresh = { it.mayRefresh(config.webAuth) })
        }
        webUi()
    }
    installMcp(config, jwks) { mcpEndpoint(tools, catalog, config.publicBaseUrl) }

    if (config.webAuth == WebAuthConfig.Open && config.publicBaseUrl.startsWith("https://")) {
        log.warn("The web page and the REST API are open to everyone; set WEB_PASSWORD or WORKOS_CLIENT_ID to require a login")
    }
    log.info("Cinema Berlin started, public base URL {}, refreshes at {} Berlin time", config.publicBaseUrl, config.refreshAt.joinToString())
    return refresh
}
