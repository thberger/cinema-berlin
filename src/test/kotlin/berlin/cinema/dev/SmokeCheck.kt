package berlin.cinema.dev

import berlin.cinema.config.AppConfig
import berlin.cinema.config.CinemaCatalogLoader
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.domain.kind
import berlin.cinema.domain.toBerlinDateTime
import berlin.cinema.domain.todayInBerlin
import berlin.cinema.service.RefreshTrigger
import berlin.cinema.service.Refresher
import berlin.cinema.service.Snapshot
import berlin.cinema.service.SourceStatus
import berlin.cinema.service.Sources
import berlin.cinema.service.buildSnapshot
import berlin.cinema.sources.PoliteHttpConfig
import berlin.cinema.sources.politeHttpClient
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import kotlin.system.exitProcess
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * Fetches every source live once, the way a refresh does, and prints what came back. For checking
 * by hand that the adapters still understand the sites; the test suite never runs it.
 *
 * - `./gradlew smoke`: the program pages only, about 40 requests.
 * - `./gradlew smoke --args=--details`: also the film pages for genres, up to ~250 requests when
 *   nothing is cached, which is every time for this script.
 *
 * The polite HTTP client applies as in production (rate limit per host, robots rules). Set
 * `SOURCE_CONTACT` as for the service. Exits with 1 if a source is stale or unreachable.
 */
fun main(args: Array<String>) {
    val unknown = args.toSet() - DETAILS
    require(unknown.isEmpty()) { "Unknown argument ${unknown.joinToString()}; the only one is $DETAILS" }
    val withDetails = DETAILS in args

    val config = AppConfig.fromEnv()
    val catalog = CinemaCatalogLoader.loadDefault()
    val clock = Clock.System
    val today = clock.todayInBerlin()
    val dates = listOf(today, today.plus(1, DateTimeUnit.DAY))

    // `use` closes the client afterwards, like try-with-resources in Java.
    val (results, took) = politeHttpClient(PoliteHttpConfig(contact = config.sourceContact)).use { http ->
        val sources = Sources.production(http, catalog, clock, withFilmDetails = withDetails)
        val started = TimeSource.Monotonic.markNow()
        val results = runBlocking { Refresher(sources, catalog).fetch(dates) }
        results to started.elapsedNow()
    }
    val snapshot = buildSnapshot(RefreshTrigger.ON_DEMAND, clock.now() - took, clock.now(), dates, catalog.cinemas, results, previous = null)

    println(SmokeReport.render(snapshot, results, took, withDetails))
    val failing = snapshot.sources.values.filter { it.state == SourceStatus.State.STALE || it.state == SourceStatus.State.UNREACHABLE }
    exitProcess(if (failing.isEmpty()) 0 else 1)
}

private const val DETAILS = "--details"

/** The printed summary. Separate from [main], so the wording stays apart from the fetching. */
internal object SmokeReport {

    fun render(snapshot: Snapshot, results: List<SourceResult>, took: Duration, withDetails: Boolean): String = buildString {
        val at = snapshot.finishedAt.toBerlinDateTime()
        val days = snapshot.days.keys.sorted()
        appendLine("Smoke check ${at.date} ${at.time.toString().take(5)} Berlin · ${days.joinToString(" and ")} · " +
            "${if (withDetails) "with film detail pages" else "program pages only (genres partly missing; --details fetches them)"} · ${took.inWholeSeconds} s")

        appendLine()
        appendLine("Sources")
        SourceId.entries.forEach { source ->
            val status = snapshot.sources[source] ?: run {
                appendLine("  ${source.displayName.padEnd(10)} no result")
                return@forEach
            }
            val shows = results.filter { it.source == source }.flatMap { it.currentShowtimes() }
            val withGenres = if (shows.isEmpty()) 0 else shows.count { it.genres.isNotEmpty() } * 100 / shows.size
            val o = status.outcomes
            appendLine(
                "  ${source.displayName.padEnd(10)} ${status.state.name.lowercase().padEnd(11)} " +
                    "cinema-days: ${o.current} current, ${o.notYetPublished} not yet published, ${o.stale} stale, ${o.unreachable + o.unreachableDates} unreachable · " +
                    "${shows.size} showtimes, ${shows.map { it.filmTitle }.distinct().size} films, $withGenres% with genres · ${status.warnings.size} warnings",
            )
        }
        val problems = snapshot.sources.values.flatMap { status -> status.problems.map { "${status.source.displayName}: $it" } }
        if (problems.isNotEmpty()) {
            appendLine()
            appendLine("Problems")
            problems.forEach { appendLine("  $it") }
        }
        val warnings = snapshot.sources.values.filter { it.warnings.isNotEmpty() }
        if (warnings.isNotEmpty()) {
            appendLine()
            appendLine("Warnings (first $SHOWN_WARNINGS per source)")
            warnings.forEach { status -> status.warnings.take(SHOWN_WARNINGS).forEach { appendLine("  ${status.source.displayName}: $it") } }
        }

        appendLine()
        appendLine("Merged program")
        days.forEach { date ->
            val day = snapshot.days.getValue(date)
            val covered = day.coverage.values.count { !it.isMissing }
            val versions = day.showtimes.groupingBy { it.version.kind.label }.eachCount().entries.sortedByDescending { it.value }
                .joinToString(", ") { (label, count) -> "$label $count" }
            appendLine("  $date: ${day.showtimes.size} showtimes at $covered of ${day.coverage.size} cinemas · $versions")
            day.coverage.values.filter { it.isFallback }.takeIf { it.isNotEmpty() }
                ?.let { list -> appendLine("    from berlin.de instead of the chain: ${list.joinToString { it.cinemaId.value }}") }
            day.coverage.values.filter { it.isMissing }.takeIf { it.isNotEmpty() }
                ?.let { list -> appendLine("    no current data: ${list.joinToString { it.cinemaId.value }}") }
        }

        val failing = snapshot.sources.values.filter { it.state == SourceStatus.State.STALE || it.state == SourceStatus.State.UNREACHABLE }
        appendLine()
        append(
            if (failing.isEmpty()) {
                "Result: OK, every source delivered usable data."
            } else {
                "Result: ATTENTION, ${failing.joinToString { "${it.source.displayName} ${it.state.name.lowercase()}" }}."
            },
        )
    }

    private fun SourceResult.currentShowtimes(): List<Showtime> = when (this) {
        is SourceResult.Unreachable -> emptyList()
        is SourceResult.Fetched -> cinemas.values.filterIsInstance<CinemaOutcome.Current>().flatMap { it.showtimes }
    }

    private const val SHOWN_WARNINGS = 5
}
