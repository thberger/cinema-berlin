package berlin.cinema.api

import berlin.cinema.domain.CinemaCatalog
import berlin.cinema.domain.toBerlinDateTime
import berlin.cinema.service.RefreshRequest
import berlin.cinema.service.RefreshService
import berlin.cinema.service.ShowtimeSearch
import berlin.cinema.service.nextPlannedRun
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.datetime.LocalTime
import kotlin.time.Clock

/**
 * Every answer depends on the current time (started showings drop out), so no browser or proxy may
 * keep one. A route-scoped plugin applies that to the whole `/api` subtree in one place.
 */
private val NoStore = createRouteScopedPlugin("NoStore") {
    onCall { call -> call.response.header(HttpHeaders.CacheControl, "no-store") }
}

/** How long a client should wait before asking again while there is no data yet. */
private const val RETRY_WITHOUT_DATA_SECONDS = 30

/**
 * The read-only REST API under `/api`, plus `POST /api/refresh`.
 *
 * Everything the web UI shows comes from here: the UI has no other data path.
 */
fun Route.apiRoutes(
    refresh: RefreshService,
    search: ShowtimeSearch,
    catalog: CinemaCatalog,
    clock: Clock,
    plannedRefreshes: List<LocalTime>,
    mayRefresh: (ApplicationCall) -> Boolean,
) {
    // Master data doesn't change while the service runs, so its JSON shape is built once.
    val cinemas = catalog.toResponse()

    route("/api") {
        installAppJson()
        install(NoStore)

        get("/showtimes") {
            // One `now` for the whole request, so "today" and the time window can't disagree.
            val now = clock.now()
            val query = try {
                ShowtimeParams.parse(call.parameters, catalog, today = now.toBerlinDateTime().date)
            } catch (e: InvalidParameter) {
                // `return@get` leaves the handler lambda, like `return` in a function.
                return@get call.respond(HttpStatusCode.BadRequest, ErrorResponse(e.message.orEmpty(), e.parameter))
            }
            val snapshot = refresh.snapshot.value
            if (snapshot == null) {
                val error = if (refresh.isRefreshing) {
                    "No showtimes yet: the first refresh after the start is still running, which takes a few minutes."
                } else {
                    "No showtimes: no refresh has finished yet. POST /api/refresh starts one."
                }
                call.response.header(HttpHeaders.RetryAfter, RETRY_WITHOUT_DATA_SECONDS.toString())
                return@get call.respond(HttpStatusCode.ServiceUnavailable, ErrorResponse(error))
            }
            call.respond(search.search(snapshot, query, now).toResponse(query, snapshot, refresh.isRefreshing, mayRefresh(call)))
        }

        get("/cinemas") {
            call.respond(cinemas)
        }

        get("/sources/status") {
            val snapshot = refresh.snapshot.value
            call.respond(
                SourcesStatusResponse(
                    refreshing = refresh.isRefreshing,
                    lastRefresh = snapshot?.toRefreshDto(),
                    nextRefreshAt = nextPlannedRun(clock.now(), plannedRefreshes).toString(),
                    sources = snapshot?.sourcesInOrder()?.map { it.toDto() }.orEmpty(),
                ),
            )
        }

        post("/refresh") {
            // Checked here too: hiding the button in the page protects nothing.
            if (!mayRefresh(call)) return@post call.respond(HttpStatusCode.Forbidden, ErrorResponse("This account may not start a refresh."))
            // `when` over the sealed answer: the compiler checks that every case is handled.
            when (val answer = refresh.requestRefresh()) {
                RefreshRequest.Started -> call.respond(HttpStatusCode.Accepted, RefreshResponse("started"))
                RefreshRequest.AlreadyRunning -> call.respond(HttpStatusCode.Accepted, RefreshResponse("already_running"))
                is RefreshRequest.CoolingDown -> {
                    val seconds = (answer.allowedAt - clock.now()).inWholeSeconds.coerceAtLeast(1)
                    call.response.header(HttpHeaders.RetryAfter, seconds.toString())
                    call.respond(HttpStatusCode.TooManyRequests, RefreshResponse("cooling_down", answer.allowedAt.toString()))
                }
            }
        }
    }
}
