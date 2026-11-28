package berlin.cinema.api

import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

@Serializable
data class HealthResponse(val status: String)

/**
 * Liveness check for Railway: "the process is up and serving HTTP".
 *
 * It deliberately says nothing about the cinema sources. A failing upstream site must not make
 * Railway restart or roll back our service. Source freshness belongs to `/api/sources/status`
 * (Phase 5).
 *
 * Defining routes as `Route` extension functions keeps each feature's routes in its own file,
 * while `routing { healthRoutes() }` still reads like Ktor's built-in DSL.
 */
fun Route.healthRoutes() {
    route("/health") {
        installAppJson()
        get {
            call.respond(HealthResponse(status = "UP"))
        }
    }
}
