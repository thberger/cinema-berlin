package berlin.cinema.api

import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.Route
import kotlinx.serialization.json.Json

/** JSON settings for our own HTTP responses (REST API and health). */
val AppJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/**
 * Installs JSON content negotiation for this route subtree only.
 *
 * It is deliberately not installed app-wide: the MCP endpoint (Phase 7) needs the SDK's own
 * `McpJson` settings, which would break polymorphic DTOs in the REST API.
 * `ContentNegotiation` is a route-scoped plugin, so each subtree gets its own configuration.
 */
fun Route.installAppJson() {
    install(ContentNegotiation) { json(AppJson) }
}
