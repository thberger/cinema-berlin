package berlin.cinema.api

import berlin.cinema.config.AppConfig
import berlin.cinema.domain.Version
import berlin.cinema.module
import berlin.cinema.service.RefreshService
import berlin.cinema.service.RefreshTrigger
import berlin.cinema.testsupport.FixedClock
import berlin.cinema.testsupport.programSources
import berlin.cinema.testsupport.showtime
import berlin.cinema.testsupport.testCatalog
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.KSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ApiRoutesTest {

    private val config = AppConfig.fromEnv(mapOf("REFRESH_ON_STARTUP" to "false"))

    /** Saturday 2026-11-28, 19:00 in Berlin. */
    private val clock = FixedClock(Instant.parse("2026-11-28T18:00:00Z"))

    private val program = listOf(
        showtime("kant-kino", "Wicked: Teil 2", "2026-11-28T19:30", genres = setOf("Musical")),
        showtime("fsk", "Sentimental Value", "2026-11-28T20:00", Version.OmU, setOf("Drama")),
        showtime("kant-kino", "Bring Her Back", "2026-11-28T20:15", Version.OV, setOf("Horror")),
        showtime("cosima", "Sentimental Value", "2026-11-28T20:30", Version.OmU, setOf("Drama")),
        showtime("yorck", "Sneak Preview", "2026-11-28T20:45", Version.Unknown("Sneak")),
        showtime("kant-kino", "Wicked: Teil 2", "2026-11-29T17:00", genres = setOf("Musical")),
    )

    /**
     * Starts the app with fake sources serving [program] and hands the [RefreshService] to [block].
     * `testApplication` starts the app lazily; `startApplication()` makes the service usable at once.
     */
    private fun withApp(gate: CompletableDeferred<Unit>? = null, block: suspend ApplicationTestBuilder.(RefreshService) -> Unit) =
        testApplication {
            lateinit var service: RefreshService
            application { service = module(config, testCatalog, programSources(program, gate), clock) }
            startApplication()
            block(service)
        }

    private suspend fun <T> HttpResponse.body(serializer: KSerializer<T>): T = AppJson.decodeFromString(serializer, bodyAsText())

    /** Real time on a real dispatcher: the refresh runs on Dispatchers.Default, outside the test's control. */
    private suspend fun RefreshService.awaitIdle() = withContext(Dispatchers.Default) {
        withTimeout(5.seconds) { while (isRefreshing || snapshot.value == null) delay(10) }
    }

    @Test
    fun `showtimes answer 503 with Retry-After until the first refresh is done`() = withApp {
        val response = client.get("/api/showtimes")

        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertEquals("30", response.headers[HttpHeaders.RetryAfter])
        assertTrue("POST /api/refresh" in response.body(ErrorResponse.serializer()).error)
    }

    @Test
    fun `the typical question as a URL`() = withApp { service ->
        service.refresh(RefreshTrigger.STARTUP)

        val response = client.get("/api/showtimes?area=inside_ring&until=22:30&lead=15")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        val body = response.body(ShowtimesResponse.serializer())
        assertEquals(
            listOf("2026-11-28T19:30 Wicked: Teil 2", "2026-11-28T20:00 Sentimental Value", "2026-11-28T20:45 Sneak Preview"),
            body.showtimes.map { "${it.start} ${it.film}" },
        )
        assertEquals(
            QueryDto("2026-11-28", "2026-11-28T19:15", "2026-11-28T22:30", 15, "inside_ring", null, emptyList(), listOf("horror")),
            body.query,
        )
        assertEquals(
            listOf(ExcludedTitleDto("Bring Her Back", ReasonDto("source_genre", "genre 'Horror' from Yorck", "horror", "Horror", listOf("yorck")), 1)),
            body.excludedTitles,
        )
        assertEquals(listOf("no_genre"), body.unclearTitles.single().reasons.map { it.code })
        assertEquals(listOf("Sneak Preview"), body.unclearTitles.map { it.title })
        assertEquals(listOf("yorck", "cinestar", "uci", "cinemaxx", "berlin_de"), body.sources.map { it.id })
        assertTrue(body.sources.all { it.state == "current" })
        assertEquals(emptyList(), body.gaps)
        assertEquals("2026-11-28T18:00:00Z", body.dataAsOf)
    }

    @Test
    fun `a showing in JSON`() = withApp { service ->
        service.refresh(RefreshTrigger.STARTUP)

        val sentimental = client.get("/api/showtimes?film=sentimental&area=Kreuzberg")
            .body(ShowtimesResponse.serializer()).showtimes.single()

        assertEquals(
            ShowtimeDto(
                start = "2026-11-28T20:00",
                film = "Sentimental Value",
                cinema = CinemaRefDto("fsk", "fsk", "Friedrichshain-Kreuzberg", "Kreuzberg", insideRing = true),
                version = "OmU",
                versionLabel = "OmU",
                is3D = false,
                genres = listOf("Drama"),
                genreDoubts = emptyList(),
                source = "berlin_de",
                fallback = false,
                keptFrom = null,
                bookingUrl = null,
                rawVersion = null,
            ),
            sentimental,
        )
    }

    @Test
    fun `tomorrow and other parameters work as in the query`() = withApp { service ->
        service.refresh(RefreshTrigger.STARTUP)

        val tomorrow = client.get("/api/showtimes?date=tomorrow").body(ShowtimesResponse.serializer())
        assertEquals(listOf("2026-11-29T17:00"), tomorrow.showtimes.map { it.start })

        val withHorror = client.get("/api/showtimes?excludeGenres=none&versions=OV").body(ShowtimesResponse.serializer())
        assertEquals(listOf("Bring Her Back"), withHorror.showtimes.map { it.film })
    }

    @Test
    fun `bad parameters are a 400 that names the parameter`() = withApp { service ->
        service.refresh(RefreshTrigger.STARTUP)

        val response = client.get("/api/showtimes?area=Kreutzberg")

        assertEquals(HttpStatusCode.BadRequest, response.status)
        val error = response.body(ErrorResponse.serializer())
        assertEquals("area", error.parameter)
        assertTrue(error.error.startsWith("Unknown district Kreutzberg. Known: "), error.error)
    }

    @Test
    fun `cinemas come with their districts for the area filter`() = withApp {
        val body = client.get("/api/cinemas").body(CinemasResponse.serializer())

        assertEquals(48, body.cinemas.size)
        assertEquals(41, body.cinemas.count { it.insideRing })
        assertEquals(DistrictDto("Friedrichshain-Kreuzberg", listOf("Friedrichshain", "Kreuzberg"), 9), body.districts.single { it.name == "Friedrichshain-Kreuzberg" })
        val kant = body.cinemas.single { it.id == "kant-kino" }
        assertEquals("yorck" to "yorck", kant.chain to kant.source)
    }

    @Test
    fun `source status before and after the first refresh`() = withApp { service ->
        val before = client.get("/api/sources/status").body(SourcesStatusResponse.serializer())
        assertNull(before.lastRefresh)
        assertEquals(emptyList(), before.sources)
        assertEquals("2026-11-28T21:00:00Z", before.nextRefreshAt)

        service.refresh(RefreshTrigger.STARTUP)

        val after = client.get("/api/sources/status").body(SourcesStatusResponse.serializer())
        assertEquals("startup", after.lastRefresh?.trigger)
        assertEquals(5, after.sources.size)
        val yorck = after.sources.first()
        assertEquals(listOf("yorck", "Yorck", "www.yorck.de", "current"), listOf(yorck.id, yorck.name, yorck.host, yorck.state))
        // A current source: its last success is this very fetch.
        assertEquals(yorck.fetchedAt, yorck.lastSuccessAt)
    }

    @Test
    fun `a refresh on demand starts once, then waits for the cooldown`() {
        val gate = CompletableDeferred<Unit>()
        withApp(gate) { service ->
            val first = client.post("/api/refresh")
            assertEquals(HttpStatusCode.Accepted, first.status)
            assertEquals(RefreshResponse("started"), first.body(RefreshResponse.serializer()))

            assertEquals(RefreshResponse("already_running"), client.post("/api/refresh").body(RefreshResponse.serializer()))
            assertTrue(client.get("/api/sources/status").body(SourcesStatusResponse.serializer()).refreshing)

            gate.complete(Unit)
            service.awaitIdle()

            val cooling = client.post("/api/refresh")
            assertEquals(HttpStatusCode.TooManyRequests, cooling.status)
            assertEquals("900", cooling.headers[HttpHeaders.RetryAfter])
            assertEquals(RefreshResponse("cooling_down", "2026-11-28T18:15:00Z"), cooling.body(RefreshResponse.serializer()))
        }
    }
}
