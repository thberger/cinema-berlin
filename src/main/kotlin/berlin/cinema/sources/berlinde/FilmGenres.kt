package berlin.cinema.sources.berlinde

import berlin.cinema.sources.HttpOutcome
import berlin.cinema.sources.fetchText
import io.ktor.client.HttpClient
import org.jsoup.Jsoup
import java.util.concurrent.ConcurrentHashMap

internal object FilmPageParser {

    /**
     * The genre of a `filmdetail.php` page, or null if it has none (events often don't).
     * berlin.de gives exactly one genre per film, as a `dt.title`/`dd.text` pair. In the selector,
     * `dt + dd` means "the dd right after the dt", and `:matchesOwn` checks the dt's own text.
     */
    fun genre(html: String): String? =
        Jsoup.parse(html)
            .select("div.article-attributes dl.list--horizontal > dt.title:matchesOwn(^Genre:$) + dd.text")
            .firstOrNull()
            // Kotlin's trim() also removes the trailing &nbsp; (U+00A0); Java's String.trim() would not.
            ?.text()?.trim()
            ?.takeIf { it.isNotEmpty() }
}

/**
 * Genres per berlin.de film ID, fetched from the film pages on demand.
 *
 * Film metadata doesn't change, so every answer is kept for the lifetime of the adapter, including
 * "no genre" (an empty set). A failed film page is *not* cached: that film simply has no genres in
 * this fetch and is tried again next time. The map is a [ConcurrentHashMap] because the adapter is a
 * long-lived singleton and two fetches may overlap.
 */
internal class FilmGenreCache(
    private val http: HttpClient,
    private val maxNewPagesPerFetch: Int,
) {
    init {
        // Checked here, when the service starts, so that fetch() can't fail on it later.
        require(maxNewPagesPerFetch >= 0) { "maxNewPagesPerFetch must not be negative, was $maxNewPagesPerFetch" }
    }

    private val genresByFilmId = ConcurrentHashMap<String, Set<String>>()

    /**
     * Returns the genres of every film in [filmIds] (empty if unknown). Requests at most
     * [maxNewPagesPerFetch] film pages that aren't cached yet, strictly one after another,
     * in the order of [filmIds]. Problems are reported to [warn]; this never fails.
     */
    suspend fun genresFor(filmIds: List<String>, warn: (String) -> Unit): Map<String, Set<String>> {
        // containsKey rather than `in`: ConcurrentHashMap's legacy Java contains() checks values, not keys.
        val uncached = filmIds.distinct().filterNot(genresByFilmId::containsKey)
        val toFetch = uncached.take(maxNewPagesPerFetch)
        if (uncached.size > toFetch.size) {
            warn("film-page limit of $maxNewPagesPerFetch reached: ${uncached.size - toFetch.size} films have no genres this time")
        }
        for (filmId in toFetch) {
            fetchGenres(filmId, warn)?.let { genresByFilmId[filmId] = it }
        }
        return filmIds.associateWith { genresByFilmId[it].orEmpty() }
    }

    /** Null if the page couldn't be loaded; an empty set if it has no genre. */
    private suspend fun fetchGenres(filmId: String, warn: (String) -> Unit): Set<String>? =
        when (val response = http.fetchText(BerlinDeUrls.filmPage(filmId))) {
            is HttpOutcome.Ok -> setOfNotNull(FilmPageParser.genre(response.body))
            is HttpOutcome.Failed -> {
                warn("no genre for film $filmId: ${response.reason}")
                null
            }
        }
}
