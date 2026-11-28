package berlin.cinema.sources.cinestar

import berlin.cinema.domain.BerlinZone
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.format.char
import kotlinx.datetime.toInstant
import kotlin.time.Instant

/**
 * A CineStar `datetime` such as `"2026-11-29 13:50 CET"`.
 *
 * [local] is the wall-clock time exactly as written; it becomes [berlin.cinema.domain.Showtime.start]
 * and decides the showing's date. [instant] is only used for comparisons with "now".
 */
internal data class CineStarDateTime(val local: LocalDateTime, val instant: Instant)

private val localFormat = LocalDateTime.Format {
    date(LocalDate.Formats.ISO)
    char(' ')
    hour()
    char(':')
    minute()
}

/**
 * Parses `"yyyy-MM-dd HH:mm CET|CEST"`, or `null` if the text has another shape.
 *
 * The time is Berlin wall-clock time either way. The abbreviation only matters for the instant in the
 * repeated hour when summer time ends (last Sunday in October): `02:30 CEST` is an hour before `02:30 CET`.
 * Without an abbreviation the Berlin zone rules decide (in that hour: the earlier, summer-time instant).
 */
internal fun parseCineStarDateTime(raw: String): CineStarDateTime? {
    val text = raw.trim()
    val offset = when (text.substringAfterLast(' ')) {
        "CET" -> UtcOffset(hours = 1)
        "CEST" -> UtcOffset(hours = 2)
        else -> null
    }
    val local = localFormat.parseOrNull(if (offset == null) text else text.substringBeforeLast(' ')) ?: return null
    val instant = if (offset != null) local.toInstant(offset) else local.toInstant(BerlinZone)
    return CineStarDateTime(local, instant)
}

/** How the site shows a showtime during a presale; mirrors the three states in the site's JS bundle. */
internal enum class Visibility { BOOKABLE, UNBOOKABLE, HIDDEN }

/**
 * Presale visibility of a showtime starting at [start], as the site computes it at [now]:
 * 1. The first schedule whose window (`startDatetime ≤ start < endDatetime`, `null` = open) covers the showtime decides.
 * 2. No such schedule, or its presale start (`datetime`) has passed: bookable.
 * 3. Otherwise `hide_showtimes`/`hide_show` hide the showtime, any other type only greys it out.
 *
 * Unparseable times behave as in the bundle (invalid dates compare false): an unparseable window bound
 * counts as open, an unparseable presale start as not yet reached.
 */
internal fun presaleVisibility(start: Instant, schedules: List<ScheduleDto>, now: Instant): Visibility {
    val schedule = schedules.firstOrNull { it.covers(start) } ?: return Visibility.BOOKABLE
    val presaleStart = schedule.datetime?.let(::parseCineStarDateTime)?.instant
    return when {
        presaleStart != null && presaleStart <= now -> Visibility.BOOKABLE
        schedule.type == "hide_showtimes" || schedule.type == "hide_show" -> Visibility.HIDDEN
        else -> Visibility.UNBOOKABLE
    }
}

private fun ScheduleDto.covers(start: Instant): Boolean {
    val windowStart = startDatetime?.let(::parseCineStarDateTime)?.instant
    val windowEnd = endDatetime?.let(::parseCineStarDateTime)?.instant
    return (windowStart == null || start >= windowStart) && (windowEnd == null || start < windowEnd)
}
