package berlin.cinema.sources.yorck

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaCatalog
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.sources.HttpOutcome
import berlin.cinema.sources.SourceAdapter
import berlin.cinema.sources.fetchText
import io.ktor.client.HttpClient
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.LocalDate
import kotlinx.datetime.format.DateTimeComponents
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Showtimes of the Yorck cinemas from `https://www.yorck.de/filme` (docs/research/yorck.md).
 *
 * One request returns the whole program as JSON embedded in the HTML. Which requested dates that
 * snapshot verifiably covers is decided by [YorckCoverage]. Secondary genres need one more
 * request per film; they hardly ever change, so they are cached per Vista film code for the
 * adapter's lifetime, and each fetch requests at most [maxDetailRequestsPerFetch] new ones.
 *
 * @param maxDetailRequestsPerFetch cap on new film detail requests per fetch (a cold start needs ~46).
 * @param catalog our master data. With it, sessions whose cinema prefix none of our cinemas has
 *   produce a warning; without it, sessions of cinemas that weren't requested are just ignored.
 */
class YorckAdapter(
    private val http: HttpClient,
    private val clock: Clock = Clock.System,
    private val maxDetailRequestsPerFetch: Int = 60,
    catalog: CinemaCatalog? = null,
) : SourceAdapter {

    init {
        require(maxDetailRequestsPerFetch >= 0) { "maxDetailRequestsPerFetch must not be negative" }
    }

    override val id: SourceId = SourceId.YORCK

    private val knownCinemaIds: Set<String>? =
        catalog?.listedBy(SourceId.YORCK)?.mapNotNullTo(mutableSetOf()) { it.externalId(SourceId.YORCK) }

    /**
     * Vista film code → secondary genres. The adapter is a long-lived singleton and fetches may
     * overlap, hence a concurrent map. Typed as `MutableMap` so that `in` means `containsKey`:
     * on `ConcurrentHashMap` itself, Java's legacy `contains` checks the *values*.
     */
    private val secondaryGenres: MutableMap<String, Set<String>> = ConcurrentHashMap()

    override suspend fun fetch(dates: List<LocalDate>, cinemas: List<Cinema>): List<SourceResult> {
        if (dates.isEmpty()) return emptyList()
        val fetchedAt = clock.now()
        return try {
            fetchProgram(dates, cinemas, fetchedAt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Safety net for the contract: a parsing bug must become a result, not escape as an exception.
            dates.map { yorckUnreachable(it, fetchedAt, "unexpected ${e::class.simpleName}: ${e.message}") }
        }
    }

    private suspend fun fetchProgram(dates: List<LocalDate>, cinemas: List<Cinema>, fetchedAt: Instant): List<SourceResult> {
        // `return` inside `when` leaves the function early; otherwise the `when` yields the value.
        val response = when (val outcome = http.fetchText(PROGRAM_URL)) {
            is HttpOutcome.Failed -> return dates.map { yorckUnreachable(it, fetchedAt, outcome.reason) }
            is HttpOutcome.Ok -> outcome
        }
        val page = when (val parsed = YorckPageParser.parse(response.body)) {
            is YorckPageParse.Invalid -> return dates.map { yorckUnreachable(it, fetchedAt, "$PROGRAM_URL: ${parsed.reason}") }
            is YorckPageParse.Parsed -> parsed.page
        }
        val generatedAt = response.headers.snapshotGeneratedAt()
        val program = YorckProgram(page, snapshotTime = generatedAt ?: fetchedAt)
        val detailWarnings = loadSecondaryGenres(page.buildId, program.filmsShown(dates, cinemas))
        val warnings = snapshotWarnings(response.headers, generatedAt, fetchedAt) +
            program.warnings(cinemas, knownCinemaIds) +
            detailWarnings
        return program.results(dates, cinemas, fetchedAt, warnings) { filmId -> secondaryGenres[filmId].orEmpty() }
    }

    /** Requests the details of films that aren't cached yet, up to the cap. Returns warnings. */
    private suspend fun loadSecondaryGenres(buildId: String?, films: List<FilmRef>): List<String> {
        val missing = films.filterNot { it.filmId in secondaryGenres }
        if (missing.isEmpty()) return emptyList()
        if (buildId == null) return listOf("No usable buildId in /filme: ${missing.size} films keep only their main genre")

        val batch = missing.take(maxDetailRequestsPerFetch)
        // Sequential on purpose: one host, and the client's rate limit would serialise them anyway.
        val failures = batch.mapNotNull { loadDetail(buildId, it) }
        return buildList {
            if (failures.isNotEmpty()) {
                add("No secondary genres for ${failures.size} of ${batch.size} films this time, e.g. ${failures.first()}")
            }
            if (missing.size > batch.size) {
                add("Film detail cap of $maxDetailRequestsPerFetch reached: ${missing.size - batch.size} films keep only their main genre for now")
            }
        }
    }

    /** Puts one film's secondary genres into the cache. Returns why that failed, or null. Failures aren't cached, so a later fetch retries. */
    private suspend fun loadDetail(buildId: String, film: FilmRef): String? =
        when (val outcome = http.fetchText(YorckFilmDetails.url(buildId, film))) {
            is HttpOutcome.Failed -> outcome.reason
            is HttpOutcome.Ok -> when (val detail = YorckFilmDetails.parse(outcome.body, film.filmId)) {
                is FilmDetail.SecondaryGenres -> {
                    secondaryGenres[film.filmId] = detail.genres
                    null
                }
                is FilmDetail.Invalid -> "${film.slug}: ${detail.reason}"
            }
        }

    private fun snapshotWarnings(headers: Headers, generatedAt: Instant?, fetchedAt: Instant): List<String> = buildList {
        val age = generatedAt?.let { fetchedAt - it }
        if (age == null) {
            add("No usable Date header: the Yorck snapshot is assumed to be from the fetch time")
        } else if (age > MAX_SNAPSHOT_AGE) {
            add("The Yorck snapshot is ${age.inWholeMinutes} min old (generated $generatedAt)")
        }
        if (headers[VERCEL_CACHE_HEADER].equals("STALE", ignoreCase = true)) {
            add("Vercel served a STALE copy of /filme (a regeneration was triggered)")
        }
    }

    private companion object {
        const val PROGRAM_URL = "$YORCK_BASE_URL/filme"
        const val VERCEL_CACHE_HEADER = "x-vercel-cache"
        val MAX_SNAPSHOT_AGE = 1.hours
    }
}

/**
 * When Vercel generated the page: the `Date` header minus `Age`, the seconds the copy spent in
 * Vercel's cache (no `Age` means a fresh render). Null without a readable `Date`.
 */
internal fun Headers.snapshotGeneratedAt(): Instant? {
    val date = get(HttpHeaders.Date)?.let(::parseHttpDate) ?: return null
    val ageSeconds = get(HttpHeaders.Age)?.trim()?.toLongOrNull() ?: 0L
    return date - ageSeconds.seconds
}

/** RFC 1123, e.g. `Sat, 28 Nov 2026 21:37:19 GMT`. */
private fun parseHttpDate(value: String): Instant? =
    try {
        DateTimeComponents.Formats.RFC_1123.parseOrNull(value.trim())?.toInstantUsingOffset()
    } catch (e: IllegalArgumentException) {
        null
    }
