package berlin.cinema.sources.cinemaxx

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.ProblemCause
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.domain.toBerlinDateTime
import berlin.cinema.sources.HttpOutcome
import berlin.cinema.sources.RegularDays
import berlin.cinema.sources.SourceAdapter
import berlin.cinema.sources.fetchText
import io.ktor.client.HttpClient
import io.ktor.client.request.accept
import io.ktor.client.request.header
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.minus
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

internal const val CINEMAXX_BASE_URL = "https://www.cinemaxx.de"

/**
 * Showtimes from the CinemaxX JSON API, the site's own `/api/microservice` proxy (docs/research/cinemaxx.md).
 *
 * Per [fetch]: a guest token (one POST, then reused for [tokenReuse]), then one films GET per date
 * and cinema, sequentially. On a 401 the token is renewed once and that request retried once.
 *
 * Validation, per date and cinema:
 * - Token or HTTP failure, unreadable JSON, or an API error envelope (`responseCode != 0` or an
 *   `errorMessage`) → unreachable. An error envelope carries no data, so it is not "stale".
 *   If every cinema of a date is unreachable, the whole date is [SourceResult.Unreachable].
 * - A `showingGroups[].date` (first 10 chars) that differs from the requested date → Stale.
 * - An empty `result` → `Current(emptyList())` for today (started shows drop out of the API, so
 *   a late evening is empty), `NotYetPublished` for a future date.
 * - A past date → Stale: started shows are gone from the API, so its listing is never complete.
 * - A future date with too few distinct films for a regular day ([RegularDays], compared with the
 *   busiest date fetched for that cinema) → `NotYetPublished`: after the film week the API still
 *   answers, but only with presales and events (e.g. a Thursday holding just two premieres).
 * - Otherwise → Current.
 *
 * Calendar day: after-midnight shows sit in the *previous* day's group. So the sessions of all
 * fetched dates are pooled (deduplicated by `sessionId`), and every Current date gets the sessions
 * whose `showTimeWithTimeZone` falls on it in Berlin. A session on a date that wasn't requested is dropped.
 * The first requested date's own after-midnight shows sit in the group of the day before it, so that
 * day is fetched too ([leadInDate]); it adds sessions to the pool but gets no result of its own.
 */
class CinemaxxAdapter(
    private val http: HttpClient,
    private val clock: Clock = Clock.System,
    tokenReuse: Duration = 11.hours,
) : SourceAdapter {

    override val id: SourceId = SourceId.CINEMAXX

    private val tokens = GuestTokens(http, clock, tokenReuse)

    override suspend fun fetch(dates: List<LocalDate>, cinemas: List<Cinema>): List<SourceResult> {
        if (cinemas.isEmpty()) return dates.map { SourceResult.Fetched(id, it, clock.now(), cinemas = emptyMap()) }

        // Without a token every request would be a 401, so fail fast instead of asking for one per request.
        val tokenFailure = tokens.current() as? TokenResult.Failed
        if (tokenFailure != null) return dates.map { SourceResult.Unreachable(id, it, clock.now(), tokenFailure.reason) }

        val now = clock.now().toBerlinDateTime()
        val today = now.date
        val leadIn = leadInDate(dates, now)
        // `map`/`flatMap` are inline, so the suspend call inside runs sequentially: one request at a time.
        val listings = (listOfNotNull(leadIn) + dates.distinct())
            .flatMap { date -> cinemas.map { cinema -> fetchListing(date, cinema, today) } }
        val pool = listings
            .flatMap { (it.day as? DayListing.Covered)?.sessions.orEmpty() }
            .distinctBy { it.dedupKey }
        val regularDays = cinemas.associate { cinema -> cinema.id to regularDaysOf(listings.filter { it.cinema == cinema }) }
        val leadInWarnings = listings.filter { it.date == leadIn }.flatMap { it.leadInWarnings() }

        val firstDate = dates.minOrNull()
        return dates.map { date ->
            val result = resultFor(date, today, listings.filter { it.date == date }, pool, regularDays)
            if (date == firstDate && result is SourceResult.Fetched) result.copy(warnings = result.warnings + leadInWarnings) else result
        }
    }

    /**
     * The day before the first requested date, if its group can still hold after-midnight shows of that
     * date: always for a future first date, and for today only until [AFTER_MIDNIGHT_END]. Later in
     * the day yesterday's late shows have all started and dropped out of the API.
     */
    private fun leadInDate(dates: List<LocalDate>, now: LocalDateTime): LocalDate? {
        val first = dates.minOrNull() ?: return null
        val needed = first > now.date || (first == now.date && now.time < AFTER_MIDNIGHT_END)
        return if (needed) first.minus(1, DateTimeUnit.DAY) else null
    }

    /** Distinct films per listing (its requested date, so after-midnight shows count for their group's day). */
    private fun regularDaysOf(listings: List<Listing>): RegularDays = RegularDays(
        listings.mapNotNull { listing ->
            val sessions = (listing.day as? DayListing.Covered)?.sessions ?: return@mapNotNull null
            listing.date to sessions.distinctBy { it.showtime.sourceFilmId ?: it.showtime.filmTitle }.size
        }.toMap(),
    )

    /** The lead-in listing's parse warnings, and its failure, which means the first date may lack its after-midnight shows. */
    private fun Listing.leadInWarnings(): List<String> = when (val day = day) {
        is DayListing.Covered -> day.warnings
        is DayListing.Failed -> listOf("${cinema.id}: listing for $date (after-midnight shows of the next day) failed: ${day.reason}")
        is DayListing.NotYetPublished, is DayListing.Stale -> emptyList()
    }

    /** One films response, read for one date and cinema. */
    private data class Listing(val date: LocalDate, val cinema: Cinema, val fetchedAt: Instant, val day: DayListing)

    private suspend fun fetchListing(date: LocalDate, cinema: Cinema, today: LocalDate): Listing {
        val cinemaxxId = cinema.externalId(id)
            ?: return Listing(date, cinema, clock.now(), DayListing.Failed("${cinema.id} has no CinemaxX cinemaId"))
        val outcome = getWithToken(filmsUrl(cinemaxxId, date))
        val fetchedAt = clock.now()
        val day = when (outcome) {
            is HttpOutcome.Failed -> DayListing.Failed(outcome.reason)
            is HttpOutcome.Ok -> CinemaxxParser.parse(outcome.body, date, today, cinema, fetchedAt)
        }
        return Listing(date, cinema, fetchedAt, day)
    }

    /** GET with the guest-token cookies. A 401 means the token is no longer accepted: renew it once, retry once. */
    private suspend fun getWithToken(url: String): HttpOutcome {
        val token = tokens.current()
        val first = get(url, token)
        // Smart cast: right of `||`, `first` is known to be an HttpOutcome.Failed.
        if (first !is HttpOutcome.Failed || !first.isUnauthorized) return first
        return get(url, tokens.renew(rejected = (token as? TokenResult.Ok)?.token))
    }

    private suspend fun get(url: String, token: TokenResult): HttpOutcome = when (token) {
        is TokenResult.Failed -> HttpOutcome.Failed(token.reason)
        is TokenResult.Ok -> http.fetchText(url) {
            accept(ContentType.Application.Json)
            header(HttpHeaders.Cookie, token.token.cookieHeader)
        }
    }

    private fun resultFor(
        date: LocalDate,
        today: LocalDate,
        listings: List<Listing>,
        pool: List<ListedSession>,
        regularDays: Map<CinemaId, RegularDays>,
    ): SourceResult {
        val fetchedAt = listings.maxOf { it.fetchedAt }
        val failures = listings.mapNotNull { it.day as? DayListing.Failed }
        if (failures.size == listings.size) {
            return SourceResult.Unreachable(id, date, fetchedAt, failures.joinToString("; ") { it.reason })
        }
        return SourceResult.Fetched(
            source = id,
            date = date,
            fetchedAt = fetchedAt,
            cinemas = listings.associate { it.cinema.id to it.day.toOutcome(date, it.cinema, pool, today, regularDays.getValue(it.cinema.id)) },
            warnings = listings.flatMap { (it.day as? DayListing.Covered)?.warnings.orEmpty() },
        )
    }

    private fun DayListing.toOutcome(
        date: LocalDate,
        cinema: Cinema,
        pool: List<ListedSession>,
        today: LocalDate,
        regularDays: RegularDays,
    ): CinemaOutcome =
        when (this) {
            is DayListing.Covered if date < today ->
                CinemaOutcome.Stale("CinemaxX drops shows once they start, so the past date $date is not covered", ProblemCause.DAY_DROPPED)
            is DayListing.Covered if date > today && !regularDays.isRegular(date) ->
                CinemaOutcome.NotYetPublished("CinemaxX: ${regularDays.thinDayReason(date)}")
            is DayListing.Covered -> CinemaOutcome.Current(
                pool.map { it.showtime }
                    .filter { it.cinemaId == cinema.id && it.start.date == date }
                    .sortedBy { it.start },
            )
            is DayListing.NotYetPublished -> CinemaOutcome.NotYetPublished(reason)
            is DayListing.Stale -> CinemaOutcome.Stale(reason)
            is DayListing.Failed -> CinemaOutcome.Unreachable(reason)
        }

    private fun filmsUrl(cinemaxxId: String, date: LocalDate): String =
        URLBuilder(CINEMAXX_BASE_URL).apply {
            appendPathSegments("api", "microservice", "showings", "cinemas", cinemaxxId, "films")
            parameters.append("showingDate", date.toString())
            parameters.append("minEmbargoLevel", "3")
            parameters.append("includesSession", "true")
            parameters.append("includeSessionAttributes", "true")
        }.buildString()
}

/** Until this time, yesterday's group can still hold after-midnight shows of today that haven't started. */
private val AFTER_MIDNIGHT_END = LocalTime(6, 0)

/** An expired or missing guest token shows up as HTTP 401 with an empty body. */
private val HttpOutcome.Failed.isUnauthorized: Boolean
    get() = status == HttpStatusCode.Unauthorized
