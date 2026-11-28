package berlin.cinema.sources.yorck

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement

/** A film whose detail page can be requested. */
internal data class FilmRef(val filmId: String, val slug: String)

internal sealed interface FilmDetail {
    /** `additionalLabels`, the genres that the listing's `mainLabel` leaves out. May be empty. */
    data class SecondaryGenres(val genres: Set<String>) : FilmDetail
    data class Invalid(val reason: String) : FilmDetail
}

/**
 * The per-film JSON that the film page loads (`/_next/data/<buildId>/de/filme/<slug>.json`).
 * We only take `pageProps.film.fields.additionalLabels` from it: the listing has the main genre only.
 */
internal object YorckFilmDetails {

    /** The build ID must come from the same `/filme` response; an old one answers 404 within minutes. */
    fun url(buildId: String, film: FilmRef): String = "$YORCK_BASE_URL/_next/data/$buildId/de/filme/${film.slug}.json"

    fun parse(body: String, expectedFilmId: String): FilmDetail {
        val root: JsonElement = try {
            yorckJson.parseToJsonElement(body)
        } catch (e: SerializationException) {
            return FilmDetail.Invalid("not JSON: ${e.message}")
        }
        val fields = root.at("pageProps", "film", "fields") ?: return FilmDetail.Invalid("no pageProps.film.fields")
        val filmId = fields.at("vistaId").strings().firstOrNull()
        if (filmId != expectedFilmId) return FilmDetail.Invalid("detail is for film $filmId, expected $expectedFilmId")
        return FilmDetail.SecondaryGenres(fields.at("additionalLabels").strings().toSet())
    }
}
