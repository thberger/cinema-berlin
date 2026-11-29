package berlin.cinema.sources.cinestar

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.sources.HttpOutcome
import berlin.cinema.sources.SourceAdapter
import berlin.cinema.sources.fetchText
import io.ktor.client.HttpClient
import io.ktor.client.request.accept
import io.ktor.http.ContentType
import kotlinx.datetime.LocalDate
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Showtimes from cinestar.de (Cubix, KulturBrauerei) via the public JSON API that the site's own frontend loads
 * (docs/research/cinestar.md).
 *
 * One request per cinema, `GET /api/cinema/{id}/show/?appVersion=1.6.0`, sent one after another. Each response
 * holds the cinema's whole future program; a result for date D gets the showings whose local start date is D.
 * Presale showtimes the site hides (`showtimeSchedules`) are dropped, greyed-out ones are kept.
 *
 * Date validation, per cinema and requested date:
 * - HTTP error, or a body that is not a JSON array → that cinema is `Unreachable`.
 *   If every cinema fails → [SourceResult.Unreachable].
 * - Any showtime whose `cinema` is another ID → `Stale` (wrong program served). A showtime without
 *   the field is kept, with a warning.
 * - Only *regular* showtimes measure the weekly program (Thursday–Wednesday, published on Tuesdays):
 *   a `_type: "movie"` show already released on the fetch date. Events and presales of upcoming films
 *   run months ahead of it. The *horizon* is the end of the unbroken run of days with enough regular
 *   films ([berlin.cinema.sources.RegularDays]), so a single special screening of a running film next
 *   Friday doesn't extend it. Then:
 *   - no regular showtimes at all → `Stale`;
 *   - date before the fetch date → `Stale` (started shows are dropped, so a past day is never complete);
 *   - the fetch date itself → `Current`, possibly empty (late evening, when all of today's shows have started);
 *   - date after the horizon → `NotYetPublished` (e.g. Thursday, asked for on Wednesday before the update);
 *   - otherwise → `Current`.
 * - A showtime that started more than 30 min before the fetch only adds a warning: the CDN served an
 *   older copy, but its data is still the source's latest word for the remaining shows.
 *
 * Warnings describe the responses, not single dates, so every date's result carries all of them.
 *
 * @param clock gives `fetchedAt`, which also decides presale visibility and the old-copy warning.
 */
class CineStarAdapter(
    private val http: HttpClient,
    private val clock: Clock = Clock.System,
) : SourceAdapter {

    override val id: SourceId = SourceId.CINESTAR

    override suspend fun fetch(dates: List<LocalDate>, cinemas: List<Cinema>): List<SourceResult> {
        val fetchedAt = clock.now()
        // `map` is an inline function, so the suspend call inside its lambda is allowed. The requests
        // run strictly one after another; nothing here starts them in parallel.
        val responses = cinemas.map { cinema -> cinema to fetchCinema(cinema, fetchedAt) }

        val failures = responses.mapNotNull { (cinema, response) ->
            (response as? CineStarResponse.Failed)?.let { "${cinema.id}: ${it.reason}" }
        }
        if (responses.isNotEmpty() && failures.size == responses.size) {
            return dates.map { date -> SourceResult.Unreachable(id, date, fetchedAt, failures.joinToString("; ")) }
        }

        val warnings = responses.flatMap { (cinema, response) -> response.warnings.map { "${cinema.id}: $it" } }
        return dates.map { date ->
            SourceResult.Fetched(
                source = id,
                date = date,
                fetchedAt = fetchedAt,
                cinemas = responses.associate { (cinema, response) -> cinema.id to response.outcomeFor(date) },
                warnings = warnings,
            )
        }
    }

    private suspend fun fetchCinema(cinema: Cinema, fetchedAt: Instant): CineStarResponse {
        val externalId = cinema.externalId(id)
            ?: return CineStarResponse.Failed("Cinema ${cinema.id} has no CineStar ID")
        return when (val outcome = http.fetchText(showsUrl(externalId)) { accept(ContentType.Application.Json) }) {
            is HttpOutcome.Failed -> CineStarResponse.Failed(outcome.reason)
            is HttpOutcome.Ok -> readSafely(outcome.body, cinema, fetchedAt)
        }
    }

    /**
     * The parser already turns bad input into values; this catch is the last guard for "never throw".
     * Parsing doesn't suspend, so no `CancellationException` can pass through here.
     */
    private fun readSafely(body: String, cinema: Cinema, fetchedAt: Instant): CineStarResponse =
        try {
            CineStarParser.read(body, cinema, fetchedAt)
        } catch (e: Exception) {
            CineStarResponse.Failed("Could not read the response: ${e::class.simpleName}: ${e.message}")
        }

    internal companion object {
        /** The constant the site's bundle sends. It is part of the CDN cache key; without it an 18-minute-old copy was served. */
        private const val APP_VERSION = "1.6.0"

        fun showsUrl(externalId: String): String =
            "https://${SourceId.CINESTAR.host}/api/cinema/$externalId/show/?appVersion=$APP_VERSION"
    }
}
