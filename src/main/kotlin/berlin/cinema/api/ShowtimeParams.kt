package berlin.cinema.api

import berlin.cinema.domain.CinemaCatalog
import berlin.cinema.domain.VersionKind
import berlin.cinema.service.Area
import berlin.cinema.service.ShowtimeQuery
import io.ktor.http.Parameters
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.plus
import kotlin.time.Duration.Companion.minutes

/** A query parameter the API can't use. The route answers 400 with the [parameter] and the message. */
class InvalidParameter(val parameter: String, message: String) : IllegalArgumentException(message)

/**
 * The query parameters of `GET /api/showtimes` and how they become a [ShowtimeQuery].
 *
 * The web UI (Phase 6) puts the same names into its own URL, so a bookmarked view is just these
 * parameters. Unknown names are rejected rather than ignored: a typo like `versoins=OmU` would
 * otherwise silently show every version.
 *
 * Lists can be comma-separated or repeated: `versions=OmU,OV` and `versions=OmU&versions=OV` are the same.
 */
object ShowtimeParams {
    const val DATE = "date"
    const val FROM = "from"
    const val UNTIL = "until"
    const val LEAD = "lead"
    const val AREA = "area"
    const val FILM = "film"
    const val VERSIONS = "versions"
    const val EXCLUDE_GENRES = "excludeGenres"

    val ALL: Set<String> = setOf(DATE, FROM, UNTIL, LEAD, AREA, FILM, VERSIONS, EXCLUDE_GENRES)

    const val AREA_ALL = "all"
    const val AREA_INSIDE_RING = "inside_ring"
    const val NO_GENRES = "none"
    const val MAX_LEAD_MINUTES = 12 * 60
    const val MAX_FILM_LENGTH = 100

    /** @param today Berlin's date at the time of the request, for `date=today` and `date=tomorrow`. */
    fun parse(parameters: Parameters, catalog: CinemaCatalog, today: LocalDate): ShowtimeQuery {
        val unknown = parameters.names() - ALL
        if (unknown.isNotEmpty()) {
            throw InvalidParameter(unknown.sorted().first(), "Unknown parameter ${unknown.sorted().joinToString()}. Known: ${ALL.joinToString()}")
        }
        return ShowtimeQuery(
            date = parameters.single(DATE)?.let { parseDate(it, today) },
            from = parameters.single(FROM)?.let { parseTime(FROM, it) },
            minLead = parameters.single(LEAD)?.let(::parseLead) ?: ShowtimeQuery.DEFAULT_MIN_LEAD,
            until = parameters.single(UNTIL)?.let { parseTime(UNTIL, it) },
            area = parameters.list(AREA)?.let { parseArea(it, catalog) } ?: Area.All,
            film = parameters.single(FILM)?.also {
                if (it.length > MAX_FILM_LENGTH) throw InvalidParameter(FILM, "film must be at most $MAX_FILM_LENGTH characters")
            },
            versions = parameters.list(VERSIONS)?.mapTo(mutableSetOf(), ::parseVersion).orEmpty(),
            excludeGenres = parseExcludedGenres(parameters),
        )
    }

    /** The one value of [name], trimmed; `null` if absent or blank. Given twice is an error, not "the first wins". */
    private fun Parameters.single(name: String): String? {
        val values = getAll(name) ?: return null
        if (values.size > 1) throw InvalidParameter(name, "$name is given ${values.size} times; give it once")
        return values.single().trim().takeIf { it.isNotEmpty() }
    }

    /** All values of [name], split at commas; `null` if absent or only blanks. */
    private fun Parameters.list(name: String): List<String>? =
        getAll(name)?.flatMap { it.split(',') }?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }

    private fun parseDate(raw: String, today: LocalDate): LocalDate = when (raw.lowercase()) {
        "today" -> today
        "tomorrow" -> today.plus(1, DateTimeUnit.DAY)
        else -> LocalDate.Formats.ISO.parseOrNull(raw)
            ?: throw InvalidParameter(DATE, "date must be today, tomorrow or a date like 2026-11-29, but was '$raw'")
    }

    private fun parseTime(name: String, raw: String): LocalTime =
        LocalTime.Formats.ISO.parseOrNull(raw) ?: throw InvalidParameter(name, "$name must be a time like 19:30, but was '$raw'")

    private fun parseLead(raw: String) =
        raw.toIntOrNull()?.takeIf { it in 0..MAX_LEAD_MINUTES }?.minutes
            ?: throw InvalidParameter(LEAD, "lead must be a whole number of minutes from 0 to $MAX_LEAD_MINUTES, but was '$raw'")

    private fun parseArea(values: List<String>, catalog: CinemaCatalog): Area {
        val keyword = values.singleOrNull()?.lowercase()
        if (keyword == AREA_ALL) return Area.All
        if (keyword == AREA_INSIDE_RING) return Area.InsideRing
        if (values.any { it.lowercase() in setOf(AREA_ALL, AREA_INSIDE_RING) }) {
            throw InvalidParameter(AREA, "area is either $AREA_ALL, $AREA_INSIDE_RING, or a list of districts, not a mix")
        }
        return try {
            Area.districts(values, catalog)
        } catch (e: IllegalArgumentException) {
            throw InvalidParameter(AREA, e.message.orEmpty())
        }
    }

    private fun parseVersion(raw: String): VersionKind =
        VersionKind.parse(raw) ?: throw InvalidParameter(
            VERSIONS,
            "Unknown version '$raw'. Known: ${VersionKind.entries.joinToString { it.label }}",
        )

    /** Absent: the default (horror). Present but empty, or `none`: no genre filter at all. */
    private fun parseExcludedGenres(parameters: Parameters): Set<String> {
        if (!parameters.contains(EXCLUDE_GENRES)) return ShowtimeQuery.DEFAULT_EXCLUDED_GENRES
        val values = parameters.list(EXCLUDE_GENRES).orEmpty()
        if (values.any { it.equals(NO_GENRES, ignoreCase = true) }) {
            if (values.size > 1) throw InvalidParameter(EXCLUDE_GENRES, "excludeGenres=$NO_GENRES can't be combined with genres")
            return emptySet()
        }
        return values.toSet()
    }
}
