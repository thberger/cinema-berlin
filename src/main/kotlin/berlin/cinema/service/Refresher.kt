package berlin.cinema.service

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaCatalog
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.sources.SourceAdapter
import berlin.cinema.sources.berlinde.BerlinDeAdapter
import berlin.cinema.sources.cinemaxx.CinemaxxAdapter
import berlin.cinema.sources.cinestar.CineStarAdapter
import berlin.cinema.sources.uci.UciAdapter
import berlin.cinema.sources.yorck.YorckAdapter
import io.ktor.client.HttpClient
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.datetime.LocalDate
import kotlin.time.Clock

/** The sources a refresh asks: the chain adapters, and berlin.de for every cinema without one. */
class Sources(val chains: List<SourceAdapter>, val berlinDe: SourceAdapter) {
    init {
        require(berlinDe.id == SourceId.BERLIN_DE) { "berlinDe must be the berlin.de adapter, not ${berlinDe.id}" }
        require(chains.none { it.id == SourceId.BERLIN_DE }) { "berlin.de is not a chain source" }
        require(chains.map { it.id }.distinct().size == chains.size) { "one adapter per chain source" }
    }

    companion object {
        /**
         * The real adapters on the shared [http] client.
         *
         * @param withFilmDetails also fetch the film pages that only supply genres (Yorck's details,
         *   berlin.de's film pages). The service always does; the smoke check skips them by default
         *   to stay at about 40 requests.
         */
        fun production(http: HttpClient, catalog: CinemaCatalog, clock: Clock = Clock.System, withFilmDetails: Boolean = true): Sources {
            // Named arguments make "0 detail requests" readable at the call site.
            val yorck = if (withFilmDetails) YorckAdapter(http, clock, catalog = catalog) else YorckAdapter(http, clock, maxDetailRequestsPerFetch = 0, catalog = catalog)
            val berlinDe = if (withFilmDetails) BerlinDeAdapter(http, clock) else BerlinDeAdapter(http, clock, maxFilmPagesPerFetch = 0)
            return Sources(
                chains = listOf(yorck, CineStarAdapter(http, clock), UciAdapter(http, clock), CinemaxxAdapter(http, clock)),
                berlinDe = berlinDe,
            )
        }
    }
}

/**
 * One fetch of all sources for the given dates (docs/sources.md §8), in two steps:
 * 1. At the same time: every chain adapter with its own cinemas, and berlin.de with the cinemas
 *    only it lists. Each runs in its own coroutine; every adapter talks to a single host and sends
 *    its requests one after the other, so this is "sequential per host, parallel across hosts".
 * 2. berlin.de once more, for the chain cinemas whose chain had no current data on some date, so
 *    that [mergeSources] has a fallback for them. Usually that is nobody, and the step is skipped.
 *    It is also skipped if berlin.de failed as a whole in step 1.
 *
 * `coroutineScope` is structured concurrency: it returns only when every `async` inside has finished.
 * If the refresh is cancelled, all of them are cancelled with it. (Adapters don't throw, so one
 * failing source can't cancel the others.)
 */
class Refresher(private val sources: Sources, private val catalog: CinemaCatalog) {

    suspend fun fetch(dates: List<LocalDate>): List<SourceResult> = coroutineScope {
        val chains = sources.chains.map { adapter -> async { adapter.fetch(dates, ownCinemas(adapter.id)) } }
        val berlinDeOnly = ownCinemas(SourceId.BERLIN_DE)
        val berlinDe = async { sources.berlinDe.fetch(dates, berlinDeOnly) }

        val chainResults = chains.awaitAll().flatten()
        val berlinDeResults = berlinDe.await()
        val fallback = fallbackCinemas(dates, chainResults)
        val berlinDeDown = berlinDeResults.all { it is SourceResult.Unreachable }

        if (fallback.isEmpty() || berlinDeDown) {
            chainResults + berlinDeResults
        } else {
            val fallbackResults = sources.berlinDe.fetch(dates, fallback)
            chainResults + berlinDeResults.zip(fallbackResults) { own, extra -> combine(own, berlinDeOnly, extra, fallback) }
        }
    }

    /** The cinemas whose primary source is [source]. */
    private fun ownCinemas(source: SourceId): List<Cinema> = catalog.cinemas.filter { it.primarySource == source }

    /** Chain cinemas that berlin.de also lists, and whose chain result isn't `Current` on at least one date. */
    private fun fallbackCinemas(dates: List<LocalDate>, chainResults: List<SourceResult>): List<Cinema> {
        val bySourceAndDate = chainResults.associateBy { it.source to it.date }
        return catalog.cinemas
            .filter { it.primarySource != SourceId.BERLIN_DE && it.externalId(SourceId.BERLIN_DE) != null }
            .filter { cinema ->
                dates.any { date ->
                    val outcome = (bySourceAndDate[cinema.primarySource to date] as? SourceResult.Fetched)?.cinemas?.get(cinema.id)
                    outcome !is CinemaOutcome.Current
                }
            }
    }
}

/**
 * Joins two results of one source for one date, from two fetches with different cinemas.
 * An `Unreachable` result has no per-cinema outcomes, so its cinemas each get the reason.
 */
internal fun combine(first: SourceResult, firstCinemas: List<Cinema>, second: SourceResult, secondCinemas: List<Cinema>): SourceResult {
    require(first.source == second.source && first.date == second.date) { "can only combine results of one source and date" }
    if (first is SourceResult.Unreachable && second is SourceResult.Unreachable) {
        val reason = listOf(first.reason, second.reason).distinct().joinToString("; ")
        return SourceResult.Unreachable(first.source, first.date, maxOf(first.fetchedAt, second.fetchedAt), reason)
    }
    return SourceResult.Fetched(
        source = first.source,
        date = first.date,
        fetchedAt = maxOf(first.fetchedAt, second.fetchedAt),
        cinemas = first.outcomesFor(firstCinemas) + second.outcomesFor(secondCinemas),
        warnings = (first.warningsOrEmpty + second.warningsOrEmpty).distinct(),
    )
}

private fun SourceResult.outcomesFor(cinemas: List<Cinema>): Map<CinemaId, CinemaOutcome> = when (this) {
    is SourceResult.Fetched -> this.cinemas
    is SourceResult.Unreachable -> cinemas.associate { it.id to CinemaOutcome.Unreachable(reason, cause) }
}

private val SourceResult.warningsOrEmpty: List<String>
    get() = (this as? SourceResult.Fetched)?.warnings.orEmpty()
