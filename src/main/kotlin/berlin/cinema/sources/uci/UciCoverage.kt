package berlin.cinema.sources.uci

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.toBerlinDateTime
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

/** Which cinema a page was requested for, and when. */
internal data class UciRequest(val cinemaId: CinemaId, val siteId: String, val fetchedAt: Instant) {
    /** "Today" is the Berlin date of the fetch, so a fixed clock in tests fixes it too. */
    val today: LocalDate = fetchedAt.toBerlinDateTime().date
}

/**
 * What this page says about [date] for the cinema in [request].
 *
 * The page itself has no "valid for" date, so coverage is inferred:
 * 1. The page must be about the requested site (`uci:cinemaId`) and rendered today: its first date
 *    filter ("Heute") must be today's Berlin date. Otherwise every date is [CinemaOutcome.Stale].
 * 2. Today is [CinemaOutcome.Current], even when empty: UCI drops shows once they have started,
 *    so an empty today late in the evening is normal.
 * 3. A later date with at least one performance is current: UCI publishes whole film weeks, and
 *    the days after the published week hold only presales and events, which are real showings too.
 * 4. A later date without performances is [CinemaOutcome.NotYetPublished]. A multiplex is never closed
 *    for a whole day; an empty day means the next film week (it starts on Thursday) isn't out yet, even
 *    when presales for later dates exist (on 2026-11-28, Thu 03.12 had none while 04.12 had some).
 * 5. A date before today is stale: the page never lists past days.
 */
internal fun UciPage.Program.outcomeOn(date: LocalDate, request: UciRequest): CinemaOutcome {
    staleReason(request)?.let { return CinemaOutcome.Stale(it) }
    if (date < request.today) return CinemaOutcome.Stale("UCI lists no past days; the page starts on ${request.today}")

    val showtimes = performances.filter { it.start.date == date }.map { it.toShowtime(request) }
    return if (date == request.today || showtimes.isNotEmpty()) {
        CinemaOutcome.Current(showtimes)
    } else {
        CinemaOutcome.NotYetPublished("UCI has no performances on $date yet; its program week isn't published")
    }
}

private fun UciPage.Program.staleReason(request: UciRequest): String? = when {
    siteId != request.siteId ->
        "UCI page is for site ${siteId ?: "(none)"}, expected site ${request.siteId}"
    renderedOn != request.today ->
        "UCI page was not rendered today: it starts on ${renderedOn ?: "(no date filter)"}, today is ${request.today}"
    else -> null
}

internal fun UciPerformance.toShowtime(request: UciRequest): Showtime =
    Showtime(
        cinemaId = request.cinemaId,
        filmTitle = film.title,
        start = start,
        version = markers.version,
        is3D = markers.is3D,
        genres = film.genres,
        source = SourceId.UCI,
        fetchedAt = request.fetchedAt,
        sourceFilmId = film.id,
        // Built from the perf_id instead of copied from the page, so it always points at UCI's booking host.
        bookingUrl = perfId?.let { UciSite.bookingUrl(it, request.siteId) } ?: film.pageUrl,
        rawVersion = markers.raw.takeIf { it.isNotBlank() },
    )
