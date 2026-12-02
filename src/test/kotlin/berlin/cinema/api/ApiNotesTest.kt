package berlin.cinema.api

import berlin.cinema.config.AppConfig
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.ProblemCause
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.Version
import berlin.cinema.module
import berlin.cinema.service.RefreshTrigger
import berlin.cinema.testsupport.FakeAdapter
import berlin.cinema.testsupport.FixedClock
import berlin.cinema.testsupport.fakeSources
import berlin.cinema.testsupport.fetched
import berlin.cinema.testsupport.showtime
import berlin.cinema.testsupport.testCatalog
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * What a showtimes answer says besides the showings: cinemas without current data, days the
 * service doesn't hold, and the reasons for doubtful genres. The brief requires the first two in
 * every answer, so they are checked in their JSON form.
 */
class ApiNotesTest {

    private val config = AppConfig.fromEnv(mapOf("REFRESH_ON_STARTUP" to "false"))

    /** Saturday 2026-11-28, 19:00 in Berlin. */
    private val clock = FixedClock(Instant.parse("2026-11-28T18:00:00Z"))
    private val kant = CinemaId("kant-kino")

    private val fsk = listOf(
        showtime("fsk", "The Rocky Horror Picture Show", "2026-11-28T20:00", Version.OV, setOf("Musical")),
        showtime("fsk", "Bugonia", "2026-11-28T20:30", Version.OmU, setOf("Thriller")),
    )

    /** Yorck has only an old program for Kant Kino, and berlin.de doesn't list it either. */
    private val sources = fakeSources(
        FakeAdapter(SourceId.YORCK) { dates, cinemas ->
            dates.map { date ->
                fetched(SourceId.YORCK, date, cinemas.associate {
                    it.id to if (it.id == kant) CinemaOutcome.Stale("old snapshot") else CinemaOutcome.Current(emptyList())
                })
            }
        },
        FakeAdapter(SourceId.BERLIN_DE) { dates, cinemas ->
            dates.map { date ->
                fetched(SourceId.BERLIN_DE, date, cinemas.associate { cinema ->
                    cinema.id to when (cinema.id) {
                        kant -> CinemaOutcome.Stale("last listed day is 2026-11-27", ProblemCause.ENDS_EARLIER)
                        else -> CinemaOutcome.Current(fsk.filter { it.cinemaId == cinema.id && it.start.date == date })
                    }
                })
            }
        },
    )

    private fun withData(block: suspend io.ktor.server.testing.ApplicationTestBuilder.() -> Unit) = testApplication {
        lateinit var refresh: berlin.cinema.service.RefreshService
        application { refresh = module(config, testCatalog, sources, clock) }
        startApplication()
        refresh.refresh(RefreshTrigger.STARTUP)
        block()
    }

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.showtimes(query: String) =
        AppJson.decodeFromString(ShowtimesResponse.serializer(), client.get("/api/showtimes?$query").bodyAsText())

    @Test
    fun `a cinema without current data comes with what each source said`() = withData {
        val body = showtimes("area=Charlottenburg")

        assertEquals(
            listOf(
                GapDto(
                    CinemaRefDto("kant-kino", "Kant Kino", "Charlottenburg-Wilmersdorf", "Charlottenburg", insideRing = true),
                    "2026-11-28",
                    listOf(
                        ProblemDto("yorck", "stale", "old snapshot"),
                        ProblemDto("berlin_de", "stale", "last listed day is 2026-11-27", "ends_earlier"),
                    ),
                ),
            ),
            body.gaps,
        )
        assertEquals("partial", body.sources.single { it.id == "yorck" }.state)
    }

    @Test
    fun `the gap is in the raw JSON too, as the web UI reads it`() = withData {
        val json = Json.parseToJsonElement(client.get("/api/showtimes?area=Charlottenburg").bodyAsText()).jsonObject

        val problem = json.getValue("gaps").jsonArray.single().jsonObject.getValue("problems").jsonArray.first().jsonObject
        assertEquals(setOf("source", "kind", "reason", "cause"), problem.keys)
    }

    @Test
    fun `an evening refresh keeps what the sites no longer list, and says so`() = testApplication {
        var evening = false
        val berlinDe = FakeAdapter(SourceId.BERLIN_DE) { dates, cinemas ->
            dates.map { date ->
                fetched(SourceId.BERLIN_DE, date, cinemas.associate { cinema ->
                    cinema.id to if (evening) CinemaOutcome.Stale("first day is tomorrow", ProblemCause.DAY_DROPPED)
                    else CinemaOutcome.Current(fsk.filter { it.cinemaId == cinema.id && it.start.date == date })
                })
            }
        }
        lateinit var refresh: berlin.cinema.service.RefreshService
        application { refresh = module(config, testCatalog, fakeSources(berlinDe), clock) }
        startApplication()
        refresh.refresh(RefreshTrigger.SCHEDULE)
        evening = true
        refresh.refresh(RefreshTrigger.SCHEDULE)

        val body = showtimes("area=Kreuzberg")
        assertEquals(listOf("The Rocky Horror Picture Show", "Bugonia"), body.showtimes.map { it.film })
        assertEquals(setOf("2026-11-28T18:00:00Z"), body.showtimes.map { it.keptFrom }.toSet())
        assertEquals(emptyList(), body.gaps)
        assertEquals(setOf("2026-11-28T18:00:00Z"), body.kept.map { it.loadedAt }.toSet())
        assertEquals(true, body.canRefresh, "an open, local service")
    }

    @Test
    fun `a day the service doesn't hold is named, with an empty list rather than an error`() = withData {
        val response = client.get("/api/showtimes?date=2026-12-05")

        assertEquals(HttpStatusCode.OK, response.status)
        val body = AppJson.decodeFromString(ShowtimesResponse.serializer(), response.bodyAsText())
        assertEquals(listOf("2026-12-05"), body.missingDates)
        assertEquals(emptyList(), body.showtimes)
    }

    @Test
    fun `doubtful genres carry their code and the details a client needs to phrase them`() = withData {
        val unclear = showtimes("area=Kreuzberg").unclearTitles.associate { it.title to it.reasons.single() }

        assertEquals(
            ReasonDto("title_mentions", "title mentions 'horror', but no source lists it as a genre", term = "horror"),
            unclear.getValue("The Rocky Horror Picture Show"),
        )
        assertEquals(
            ReasonDto("only_berlin_de_genre", "only berlin.de's single genre is known: 'Thriller'", genre = "Thriller"),
            unclear.getValue("Bugonia"),
        )
    }
}
