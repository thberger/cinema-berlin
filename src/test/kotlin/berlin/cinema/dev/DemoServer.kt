package berlin.cinema.dev

import berlin.cinema.config.AppConfig
import berlin.cinema.config.CinemaCatalogLoader
import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaCatalog
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.ProblemCause
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.domain.Version
import berlin.cinema.domain.todayInBerlin
import berlin.cinema.module
import berlin.cinema.service.Sources
import berlin.cinema.sources.SourceAdapter
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The whole application with made-up showtimes instead of the cinema sites, for work on the web UI
 * and MCP: `./gradlew runDemo`, then http://localhost:8080. Restarting it costs the sources nothing.
 *
 * It lives in the test sources, so it never ends up in the production jar. The program is generated
 * for today and tomorrow and covers what the UI must show: horror that is filtered out, films whose
 * genre is unclear, a berlin.de fallback, a cinema without current data, 3D, a dub and late shows.
 */
fun main() {
    // MCP without auth: the demo only listens on 127.0.0.1.
    // The login settings pass through, to try them: WEB_PASSWORD=… ./gradlew runDemo
    val loginSettings = listOf("WEB_PASSWORD", "WORKOS_CLIENT_ID", "SESSION_SECRET", "ALLOWED_USERS")
    val env = mapOf("PORT" to (System.getenv("PORT") ?: "8080"), "MCP_AUTH" to "none") + System.getenv().filterKeys { it in loginSettings }
    val config = AppConfig.fromEnv(env)
    val catalog = CinemaCatalogLoader.loadDefault()
    embeddedServer(Netty, port = config.port, host = "127.0.0.1") {
        module(config, catalog, demoSources(catalog))
    }.start(wait = true)
}

private data class DemoFilm(val title: String, val genres: Set<String>, val version: Version, val is3D: Boolean = false)

private val films = listOf(
    DemoFilm("Sentimental Value", setOf("Drama"), Version.OmU),
    DemoFilm("Wicked: Teil 2", setOf("Musical", "Fantasy"), Version.DF),
    DemoFilm("Bring Her Back", setOf("Horror", "Thriller"), Version.OV),
    DemoFilm("Die Tribute von Panem – Sunrise on the Reaping", setOf("Science Fiction", "Action"), Version.DF, is3D = true),
    DemoFilm("One Battle After Another", setOf("Action", "Drama"), Version.OmeU),
    DemoFilm("Sneak Preview", emptySet(), Version.Unknown("Sneak")),
    DemoFilm("Bugonia", setOf("Thriller"), Version.OmU),
    DemoFilm("Zoomania 2", setOf("Animation", "Kinderfilm"), Version.DF),
    DemoFilm("Das Mädchen mit der Nadel", setOf("Drama", "Geschichte"), Version.OmU),
    DemoFilm("Hamnet", setOf("Drama"), Version.OV),
    DemoFilm("Мавка. Справжній міф", setOf("Animation"), Version.Dub("Ukrainisch")),
    DemoFilm("The Rocky Horror Picture Show", setOf("Musical"), Version.OV),
)

/** Cinemas whose chain site is "stale" in the demo, so berlin.de steps in. */
private val fallbackCinemas = setOf(CinemaId("delphi-lux"))

/** A cinema that has no current data tomorrow, so the UI shows a gap. */
private val gapCinema = CinemaId("filmkunst-66")

private val startTimes = listOf(LocalTime(13, 45), LocalTime(16, 0), LocalTime(18, 15), LocalTime(20, 30), LocalTime(22, 45))

/** A few showings per cinema and day, spread over the films and the day, the same on every start. */
private fun programFor(cinema: Cinema, index: Int, date: LocalDate, source: SourceId, now: Instant): List<Showtime> =
    startTimes.mapIndexed { slot, time ->
        val film = films[(index * 3 + slot + date.day) % films.size]
        val start = LocalDateTime(date, LocalTime(time.hour, (time.minute + index * 5) % 60))
        Showtime(
            cinemaId = cinema.id,
            filmTitle = film.title,
            start = start,
            version = film.version,
            is3D = film.is3D,
            // berlin.de names at most one genre, like the real site.
            genres = if (source == SourceId.BERLIN_DE) film.genres.take(1).toSet() else film.genres,
            source = source,
            fetchedAt = now,
            bookingUrl = "https://${source.host}/",
        )
    }.filterIndexed { slot, _ -> (slot + index) % 4 != 0 } // not every cinema plays every slot

private class DemoAdapter(override val id: SourceId, private val catalog: CinemaCatalog, private val clock: Clock) : SourceAdapter {
    override suspend fun fetch(dates: List<LocalDate>, cinemas: List<Cinema>): List<SourceResult> {
        // Long enough to see the page's "no data yet" state after a start.
        delay(3.seconds)
        val now = clock.now()
        return dates.map { date ->
            SourceResult.Fetched(id, date, now, cinemas.associate { cinema -> cinema.id to outcome(cinema, date, now) })
        }
    }

    private fun outcome(cinema: Cinema, date: LocalDate, now: Instant): CinemaOutcome {
        val index = catalog.cinemas.indexOf(cinema)
        return when {
            id != SourceId.BERLIN_DE && cinema.id in fallbackCinemas -> CinemaOutcome.Stale("demo: the chain site shows last week")
            cinema.id == gapCinema && date != clock.todayInBerlin() -> CinemaOutcome.Stale("demo: list ends early", ProblemCause.ENDS_EARLIER)
            id == SourceId.BERLIN_DE && date == clock.todayInBerlin() && index % 5 == 0 && cinema.primarySource == id ->
                CinemaOutcome.Stale("demo: day dropped", ProblemCause.DAY_DROPPED)
            cinema.id == CinemaId("wolf") -> CinemaOutcome.Unreachable("demo: HTTP 410", ProblemCause.PAGE_REMOVED)
            else -> CinemaOutcome.Current(programFor(cinema, index, date, id, now))
        }
    }
}

private fun demoSources(catalog: CinemaCatalog, clock: Clock = Clock.System) = Sources(
    chains = listOf(SourceId.YORCK, SourceId.CINESTAR, SourceId.UCI, SourceId.CINEMAXX).map { DemoAdapter(it, catalog, clock) },
    berlinDe = DemoAdapter(SourceId.BERLIN_DE, catalog, clock),
)
