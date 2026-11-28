package berlin.cinema.sources.cinestar

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * DTOs that mirror `GET /api/cinema/{id}/show/` one to one (only the fields we use).
 * Every field is nullable or has a default, so a missing field never breaks decoding;
 * the parser decides what a missing value means.
 */

/**
 * `ignoreUnknownKeys`: the API sends many fields we don't need (poster, trailer, ...).
 * `coerceInputValues`: an explicit `null` for a field with a default (e.g. `"genres": null`) yields the default.
 */
internal val cineStarJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

/**
 * One film (`_type: "movie"`) or event (`_type: "event"`) at one cinema.
 *
 * The show-level `attributes` is deliberately not declared: it is an object with numeric keys
 * for movies but an array for events. The showtime-level [ShowtimeDto.attributes] is what we use.
 */
@Serializable
internal data class ShowDto(
    @SerialName("_type") val type: String? = null,
    /** Per cinema: the same film has different show IDs at Cubix and KulturBrauerei. */
    val id: Long? = null,
    val title: String? = null,
    /** The primary genre for movies, but the event type ("Sneak", "Preview") for events. */
    val subtitle: String? = null,
    val genres: List<String> = emptyList(),
    /** Cross-cinema film ID. Absent on many events. */
    val movie: Long? = null,
    /** Release date, e.g. "2026-11-19 00:00 CET". */
    val startDate: String? = null,
    /** Relative link to the film page, e.g. "/kino-berlin-cubix-am-alexanderplatz/film/wie-verhext". */
    val detailLink: String? = null,
    val showtimes: List<ShowtimeDto> = emptyList(),
    val showtimeSchedules: List<ScheduleDto>? = null,
    val showtimeSchedule: ScheduleDto? = null,
) {
    val isEvent: Boolean get() = type == "event"

    /** The site's own rule: the array if there is one, otherwise the single schedule. */
    val schedules: List<ScheduleDto> get() = showtimeSchedules ?: listOfNotNull(showtimeSchedule)
}

@Serializable
internal data class ShowtimeDto(
    val id: Long? = null,
    /** Shortened, decorated title ("Wie verhext 3D (OV)"). Only used to cross-check the version, never as the title. */
    val name: String? = null,
    val cinema: Long? = null,
    /** "2026-11-29 13:50 CET": Berlin wall-clock time plus a zone abbreviation. */
    val datetime: String? = null,
    /** The Vista session ID: the session key for deduplication and booking links. */
    val systemId: String? = null,
    val system: String? = null,
    /** Kept as a raw [JsonElement] and read with [attributeCodes], which accepts both shapes the API uses. */
    val attributes: JsonElement? = null,
)

/** A presale rule ("Der Vorverkauf startet am 30.11.26, 12 Uhr"), see [presaleVisibility]. */
@Serializable
internal data class ScheduleDto(
    /** When the presale starts. */
    val datetime: String? = null,
    /** Optional window of showtimes the rule applies to; `null` means open-ended. */
    val startDatetime: String? = null,
    val endDatetime: String? = null,
    /** `hide_showtimes` or `hide_show` hide matching showtimes until [datetime]; anything else greys them out. */
    val type: String? = null,
)

/**
 * Reads CineStar `attributes` in either shape as a list of codes:
 * an array `["2D","LANG_DE"]` or an object with numeric keys `{"0":"2D","2":"LANG_DE"}`.
 *
 * An extension function on a nullable type (`JsonElement?`), so callers don't need a null check first.
 * Non-string entries are skipped.
 */
internal fun JsonElement?.attributeCodes(): List<String> = when (this) {
    is JsonArray -> mapNotNull { it.stringOrNull() }
    is JsonObject -> values.mapNotNull { it.stringOrNull() }
    else -> emptyList()
}

private fun JsonElement.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
