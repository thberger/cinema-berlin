package berlin.cinema.sources.cinemaxx

import kotlinx.serialization.Serializable

/*
 * DTOs for `GET /api/microservice/showings/cinemas/{cinemaId}/films`, reduced to the fields we read.
 * Every property has a default, so a field the API leaves out (or sends as null, see
 * `coerceInputValues` in CinemaxxParser) doesn't make the whole response unreadable.
 */

/** The envelope: `{"result":[...],"responseCode":0,"errorMessage":null}`. */
@Serializable
internal data class FilmsResponse(
    val result: List<FilmDto>? = null,
    val responseCode: Int? = null,
    val errorMessage: String? = null,
)

@Serializable
internal data class FilmDto(
    /** Vista film code, e.g. "HO00001675". */
    val filmId: String? = null,
    /** German title, sometimes with leading/trailing spaces. */
    val filmTitle: String = "",
    val genres: List<String> = emptyList(),
    val showingGroups: List<ShowingGroupDto> = emptyList(),
)

/** One "day" of a film. Careful: after-midnight sessions sit in the previous day's group. */
@Serializable
internal data class ShowingGroupDto(
    /** Local midnight, e.g. "2026-11-29T00:00:00". */
    val date: String? = null,
    val sessions: List<SessionDto> = emptyList(),
)

@Serializable
internal data class SessionDto(
    val sessionId: String? = null,
    /** Site-relative, e.g. "/buchtickets/zusammenfassung/1107/HO00001711/97876" (robots-disallowed: link only). */
    val bookingUrl: String? = null,
    /** Start with offset, e.g. "2026-11-29T12:10:00+01:00". The only field that gives the true calendar day. */
    val showTimeWithTimeZone: String? = null,
    val attributes: List<AttributeDto> = emptyList(),
)

/** A session marker such as `{"value":"om-u","attributeType":"Session"}`. We match on [value], not on the display name. */
@Serializable
internal data class AttributeDto(
    val value: String? = null,
    /** "Language", "Session", "Session_Special" or "Movie". */
    val attributeType: String? = null,
)
