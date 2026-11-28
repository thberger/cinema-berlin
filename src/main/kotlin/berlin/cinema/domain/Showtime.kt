package berlin.cinema.domain

import kotlinx.datetime.LocalDateTime
import kotlin.time.Instant

/** One showing of one film at one cinema, normalised from any source. */
data class Showtime(
    val cinemaId: CinemaId,
    /** Display title: HTML-unescaped, trimmed, without version suffixes like " (OmU)". */
    val filmTitle: String,
    /** Wall-clock start time in Europe/Berlin. A `LocalDateTime`, because that's what people read on a program. */
    val start: LocalDateTime,
    val version: Version,
    val is3D: Boolean,
    /** All genres the source gives, primary and secondary, as written by the source (e.g. "Horror", "Horrorfilm"). */
    val genres: Set<String>,
    val source: SourceId,
    val fetchedAt: Instant,
    /** The source's film ID, e.g. Yorck "HO00006070", berlin.de "317282". Used to cache film details. */
    val sourceFilmId: String? = null,
    /** Link to the source's film or booking page. Only ever used as a link, never fetched. */
    val bookingUrl: String? = null,
    /** The raw version/format markers as the source sent them (e.g. "OmU,SV"), for transparency. */
    val rawVersion: String? = null,
)
