package berlin.cinema.sources.uci

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.ProblemCause
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.sources.HttpOutcome
import berlin.cinema.sources.SourceAdapter
import berlin.cinema.sources.fetchText
import io.ktor.client.HttpClient
import io.ktor.client.request.accept
import io.ktor.http.ContentType
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * UCI Kinowelt (uci-kinowelt.de). There is no schedule API: one server-rendered HTML page per cinema,
 * `/kinoprogramm/{slug}/{siteId}/list`, lists every performance from now until the end of the presales.
 *
 * One request per cinema, however many dates are asked for. It sends no cookies and no query
 * parameters: UCI's CDN varies on `Cookie`, and either would bypass its 15-minute cache.
 * Whether a page covers a date (current, not yet published, stale) is decided in UciCoverage.kt.
 *
 * If no cinema yields a readable page, the whole source is [SourceResult.Unreachable]; otherwise
 * cinemas whose request failed get [CinemaOutcome.Unreachable]. Warnings describe the whole fetch,
 * so every date's result carries them.
 */
class UciAdapter(
    private val http: HttpClient,
    private val clock: Clock = Clock.System,
) : SourceAdapter {

    override val id: SourceId = SourceId.UCI

    override suspend fun fetch(dates: List<LocalDate>, cinemas: List<Cinema>): List<SourceResult> {
        if (dates.isEmpty()) return emptyList()
        val fetchedAt = clock.now()
        // One after the other on purpose: it's a single host. `associate` is inline, so it may call suspend functions.
        val pages: Map<CinemaId, CinemaPage> = cinemas.associate { cinema -> cinema.id to fetchPage(cinema, fetchedAt) }

        val readPages = pages.values.filterIsInstance<CinemaPage.Read>()
        if (cinemas.isNotEmpty() && readPages.isEmpty()) {
            val reason = pages.mapNotNull { (cinemaId, page) -> (page as? CinemaPage.Failed)?.let { "$cinemaId: ${it.reason}" } }
                .joinToString("; ")
            // One cause for the whole source only if every cinema failed for it.
            val cause = pages.values.map { (it as? CinemaPage.Failed)?.cause }.distinct().singleOrNull()
            return dates.map { date -> SourceResult.Unreachable(id, date, fetchedAt, reason, cause) }
        }

        val warnings = readPages.flatMap { page -> page.program.warnings.map { "UCI site ${page.request.siteId}: $it" } }
        return dates.map { date ->
            SourceResult.Fetched(
                source = id,
                date = date,
                fetchedAt = fetchedAt,
                cinemas = pages.mapValues { (_, page) -> page.outcomeOn(date) },
                warnings = warnings,
            )
        }
    }

    private suspend fun fetchPage(cinema: Cinema, fetchedAt: Instant): CinemaPage {
        val siteId = cinema.externalId(SourceId.UCI)
            ?: return CinemaPage.Failed("${cinema.id} has no UCI site ID")
        val url = UciSite.programUrl(siteId)
            ?: return CinemaPage.Failed("No UCI slug known for site $siteId; add it to UciSite")

        return when (val response = http.fetchText(url) { accept(ContentType.Text.Html) }) {
            // Cloudflare usually sends its challenge with HTTP 403; name it, so the status page says what happened.
            is HttpOutcome.Failed ->
                if (response.headers[CF_MITIGATED] == "challenge") CinemaPage.Failed("Cloudflare challenge from $url", ProblemCause.BOT_CHECK)
                else CinemaPage.Failed(response.reason)
            is HttpOutcome.Ok -> read(response, url, UciRequest(cinema.id, siteId, fetchedAt))
        }
    }

    private fun read(response: HttpOutcome.Ok, url: String, request: UciRequest): CinemaPage {
        if (response.headers[CF_MITIGATED] == "challenge") return CinemaPage.Failed("Cloudflare challenge from $url", ProblemCause.BOT_CHECK)
        val page = try {
            UciProgramParser.parse(response.body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return CinemaPage.Failed("Unreadable page from $url: ${e::class.simpleName}: ${e.message}")
        }
        return when (page) {
            UciPage.BotChallenge -> CinemaPage.Failed("Cloudflare challenge instead of the program from $url", ProblemCause.BOT_CHECK)
            is UciPage.Program -> CinemaPage.Read(page, request)
        }
    }

    /** One cinema's request: a page that was read, or why there is none. */
    private sealed interface CinemaPage {
        data class Read(val program: UciPage.Program, val request: UciRequest) : CinemaPage
        data class Failed(val reason: String, val cause: ProblemCause? = null) : CinemaPage
    }

    private fun CinemaPage.outcomeOn(date: LocalDate): CinemaOutcome = when (this) {
        is CinemaPage.Read -> program.outcomeOn(date, request)
        is CinemaPage.Failed -> CinemaOutcome.Unreachable(reason, cause)
    }

    private companion object {
        /** Cloudflare marks challenge responses with `cf-mitigated: challenge`. */
        const val CF_MITIGATED = "cf-mitigated"
    }
}
