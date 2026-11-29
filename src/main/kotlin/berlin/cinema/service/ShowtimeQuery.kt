package berlin.cinema.service

import berlin.cinema.domain.BerlinZone
import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaCatalog
import berlin.cinema.domain.VersionKind
import berlin.cinema.domain.toBerlinDateTime
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * One search for showtimes: the central query behind the REST API, the web UI and MCP.
 *
 * Every property has a default, so `ShowtimeQuery()` means "what starts in the next two hours,
 * at least 15 minutes from now, anywhere, without horror". Callers set only what they need:
 * `ShowtimeQuery(area = Area.InsideRing, until = LocalTime(22, 30))`. Named arguments with defaults
 * replace the builder pattern you would write in Java.
 *
 * @property date the program day; `null` is today in Berlin.
 * @property from earliest start on [date]; `null` is now for today and 00:00 for a later day.
 * @property minLead how far ahead of now a showing must start, e.g. the way to the cinema.
 *   Started showings are never in a result, whatever [from] says.
 * @property until latest start. A time before 06:00 that is earlier than [from] means the night
 *   after [date] ("from 20:00 until 01:00"). `null` is [from] + 2 h, or the whole day for a later
 *   day without [from].
 * @property film part of a title, typos allowed (see [FilmText.matchesFilm]); `null` is every film.
 * @property versions the version kinds to show; empty is all of them.
 * @property excludeGenres genre terms to leave out, matched as part of a genre name ("horror"
 *   also catches "Horrorfilm"); empty turns the genre filter off.
 */
data class ShowtimeQuery(
    val date: LocalDate? = null,
    val from: LocalTime? = null,
    val minLead: Duration = DEFAULT_MIN_LEAD,
    val until: LocalTime? = null,
    val area: Area = Area.All,
    val film: String? = null,
    val versions: Set<VersionKind> = emptySet(),
    val excludeGenres: Set<String> = DEFAULT_EXCLUDED_GENRES,
) {
    init {
        require(!minLead.isNegative()) { "minLead must not be negative, was $minLead" }
    }

    /**
     * The concrete time span this query covers at [now]: both ends inclusive, in Berlin wall-clock time.
     * The window may end on the next day, so a search can span two program days.
     */
    fun window(now: Instant): TimeWindow {
        val nowHere = now.toBerlinDateTime()
        val day = date ?: nowHere.date
        val isToday = day == nowHere.date

        val start = when {
            from != null -> LocalDateTime(day, from)
            isToday -> nowHere
            else -> LocalDateTime(day, LocalTime(0, 0))
        }
        // Nothing that has started or starts within the lead time, even if `from` is earlier.
        val earliest = maxOf(start, (now + minLead).toWholeMinute(roundUp = true).toBerlinDateTime())

        val end = when {
            until != null -> untilAfter(start, day, until)
            from == null && !isToday -> LocalDateTime(day, END_OF_DAY)
            // Through Instant, so that "+ 2 h" stays right on the night the clocks change.
            else -> (start.toInstant(BerlinZone) + DEFAULT_SPAN).toWholeMinute(roundUp = false).toBerlinDateTime()
        }
        return TimeWindow(date = day, from = earliest, until = end)
    }

    /**
     * Showings start on whole minutes, so rounding the window's ends inwards to whole minutes changes
     * no result. It keeps the window readable: "20:14" instead of "20:13:07.986525". Berlin's offset
     * from UTC is whole hours, so a whole minute in UTC is one in Berlin too.
     */
    private fun Instant.toWholeMinute(roundUp: Boolean): Instant {
        val floor = Instant.fromEpochSeconds(epochSeconds - epochSeconds.mod(60L))
        return if (roundUp && floor < this) floor + 1.minutes else floor
    }

    private fun untilAfter(start: LocalDateTime, day: LocalDate, until: LocalTime): LocalDateTime {
        val sameDay = LocalDateTime(day, until)
        val isLateNight = sameDay < start && until < LATE_NIGHT_END
        return if (isLateNight) LocalDateTime(day.plus(1, DateTimeUnit.DAY), until) else sameDay
    }

    companion object {
        val DEFAULT_MIN_LEAD: Duration = 15.minutes
        val DEFAULT_SPAN: Duration = 2.hours
        val DEFAULT_EXCLUDED_GENRES: Set<String> = setOf("horror")

        /** Until this time, an `until` earlier than `from` is read as the night after the program day. */
        val LATE_NIGHT_END = LocalTime(6, 0)
        private val END_OF_DAY = LocalTime(23, 59, 59)
    }
}

/** A span of Berlin wall-clock time, both ends inclusive. [date] is the program day the query asked for. */
data class TimeWindow(val date: LocalDate, val from: LocalDateTime, val until: LocalDateTime) {

    /** `operator fun contains` makes `start in window` work, like `x in range`. */
    operator fun contains(start: LocalDateTime): Boolean = start >= from && start <= until

    /** The calendar days the window touches; empty if it ends before it starts (e.g. "until" already passed). */
    val dates: List<LocalDate>
        get() = if (until < from) {
            emptyList()
        } else {
            generateSequence(from.date) { it.plus(1, DateTimeUnit.DAY) }.takeWhile { it <= until.date }.toList()
        }
}

/**
 * Where the cinemas of a search are. A `sealed interface` with `data object` cases for the fixed
 * choices and a `data class` for the one that carries data, like an enum whose entries may differ in shape.
 */
sealed interface Area {
    /** `operator fun contains` makes `cinema in area` read naturally. */
    operator fun contains(cinema: Cinema): Boolean

    data object All : Area {
        override fun contains(cinema: Cinema): Boolean = true
    }

    /** Inside the S-Bahn ring, as classified in cinemas.yaml. */
    data object InsideRing : Area {
        override fun contains(cinema: Cinema): Boolean = cinema.insideRing
    }

    /**
     * Cinemas in any of these Bezirke or Ortsteile, as spelled in cinemas.yaml. Build it with
     * [districts], which accepts any spelling and rejects unknown names. "Mitte" and "Neukölln" are
     * both a Bezirk and an Ortsteil; the Bezirk includes the Ortsteil, so the Bezirk is what you get.
     */
    data class Districts(val names: Set<String>) : Area {
        override fun contains(cinema: Cinema): Boolean = cinema.district in names || cinema.ortsteil in names
    }

    companion object {
        /**
         * Resolves what someone typed ("kreuzberg", "Neukoelln", "Charlottenburg-Wilmersdorf") to the
         * names in [catalog]. Fails with the list of known names, so a caller can show a helpful error.
         */
        fun districts(names: Collection<String>, catalog: CinemaCatalog): Districts {
            val known: Map<String, String> = catalog.cinemas
                .flatMap { listOf(it.district, it.ortsteil) }
                .associateBy(FilmText::normalize)
            val unknown = names.filter { FilmText.normalize(it) !in known }
            require(names.isNotEmpty() && unknown.isEmpty()) {
                val offered = known.values.distinct().sorted().joinToString()
                if (names.isEmpty()) "No district given. Known: $offered" else "Unknown district ${unknown.joinToString()}. Known: $offered"
            }
            return Districts(names.mapTo(mutableSetOf()) { known.getValue(FilmText.normalize(it)) })
        }
    }
}
