package berlin.cinema

import berlin.cinema.api.healthRoutes
import berlin.cinema.config.AppConfig
import io.ktor.http.HttpHeaders
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.callid.CallId
import io.ktor.server.plugins.callid.callIdMdc
import io.ktor.server.plugins.callid.generate
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.routing.routing
import org.slf4j.event.Level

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
 * Wires the whole application: plugins and routes.
 *
 * It is an extension function on [Application] rather than a class with an `init` method,
 * so `main` and tests (`testApplication { application { module(config) } }`) call the same
 * code. Dependencies come in as parameters, which keeps this plain constructor injection
 * with no DI container.
 */
fun Application.module(config: AppConfig) {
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

    routing {
        healthRoutes()
    }

    log.info("Cinema Berlin started, public base URL {}", config.publicBaseUrl)
}
