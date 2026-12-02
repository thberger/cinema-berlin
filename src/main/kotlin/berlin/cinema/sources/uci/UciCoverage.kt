package berlin.cinema.sources.uci

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.ProblemCause
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.toBerlinDateTime
import berlin.cinema.sources.RegularDays
import kotlinx.datetime.LocalDate
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Which cinema a page was requested for, and when. */
internal data class UciRequest(val cinemaId: CinemaId, val siteId: String, val fetchedAt: Instant) {
    /** "Today" is the Berlin date of the fetch, so a fixed clock in tests fixes it too. */
    val today: LocalDate = fetchedAt.toBerlinDateTime().date

    /**
     * The oldest render day a usable page can have. UCI's CDN keeps a page up to 15 minutes, so just
     * after midnight it may still serve the rendering from shortly before. That copy lists every show
     * of the new day, so it is not stale.
     */
    val earliestRenderDay: LocalDate = (fetchedAt - CDN_COPY_MAX_AGE).toBerlinDateTime().date

    private companion object {
        /** The CDN's 15 minutes plus a margin. */
        val CDN_COPY_MAX_AGE = 30.minutes
    }
}

/**
 * What this page says about [date] for the cinema in [request].
 *
 * The page itself has no "valid for" date, so coverage is inferred:
 * 1. The page must be about the requested site (`uci:cinemaId`) and recent: its first date filter
 *    ("Heute") must be today's Berlin date, or yesterday's in the first minutes after midnight
 *    ([UciRequest.earliestRenderDay]). Otherwise every date is [CinemaOutcome.Stale].
 * 2. A date before today is stale: the page never lists past days.
 * 3. Today is [CinemaOutcome.Current], even when empty: UCI drops shows once they have started,
 *    so an empty today late in the evening is normal.
 * 4. A later date is current up to the end of the regular program ([RegularDays.horizon]), counted in
 *    distinct films per day. After it, UCI lists only presales and events (on 2026-11-28: Thu 03.12
 *    none, then at most 3 films a day), so those days are [CinemaOutcome.NotYetPublished] even with
 *    sessions: a day showing two premieres isn't the cinema's program.
 */
internal fun UciPage.Program.outcomeOn(date: LocalDate, request: UciRequest): CinemaOutcome {
    staleReason(request)?.let { return CinemaOutcome.Stale(it) }
    if (date < request.today) return CinemaOutcome.Stale("UCI lists no past days; the page starts on ${request.today}", ProblemCause.DAY_DROPPED)

    val showtimes = performances.filter { it.start.date == date }.map { it.toShowtime(request) }
    if (date == request.today) return CinemaOutcome.Current(showtimes)

    val regularDays = RegularDays.of(performances, day = { it.start.date }, film = { it.film.id ?: it.film.title })
    val horizon = regularDays.horizon(request.today)
    return when {
        horizon != null && date <= horizon -> CinemaOutcome.Current(showtimes)
        showtimes.isEmpty() -> CinemaOutcome.NotYetPublished("UCI has no performances on $date yet; its program week isn't published")
        else -> CinemaOutcome.NotYetPublished("UCI: ${regularDays.thinDayReason(date)}")
    }
}

private fun UciPage.Program.staleReason(request: UciRequest): String? = when {
    siteId != request.siteId ->
        "UCI page is for site ${siteId ?: "(none)"}, expected site ${request.siteId}"
    renderedOn == null || renderedOn !in request.earliestRenderDay..request.today ->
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
