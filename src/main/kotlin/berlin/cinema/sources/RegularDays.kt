package berlin.cinema.sources

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlin.math.ceil

/**
 * Tells one chain cinema's regular program days apart from the presale and event days after them.
 *
 * The chain sources list every bookable showing, months ahead, but the full program only up to the
 * end of the current film week (Thursday–Wednesday). After that come presales and events. A premiere
 * can fill a day with sessions, but only of one or two films, so days are told apart by their number
 * of *distinct films*, not of sessions. Seen on 2026-11-28 (regular days vs. the days after them):
 * UCI Mercedes Platz 20–31 films vs. at most 3; CinemaxX Potsdamer Platz 22–32 vs. at most 3;
 * CineStar 9–15 released films vs. none. Avengers' premiere day had 20 sessions, but of 2 films.
 *
 * A day is *regular* if it has at least [minFilms] films: a third of the busiest known day's count,
 * but never fewer than [MIN_FILMS]. The floor matters when the busiest known day is thin itself, e.g.
 * late on a Wednesday before the next week is out, when only today's last shows and presales are left.
 *
 * Yorck has its own rule (YorckCoverage), because one Yorck response covers 14 cinemas at once.
 *
 * @param filmsPerDay the number of distinct films per day, as one cinema's response lists them.
 */
internal class RegularDays(private val filmsPerDay: Map<LocalDate, Int>) {

    val minFilms: Int = maxOf(MIN_FILMS, ceil((filmsPerDay.values.maxOrNull() ?: 0) * SHARE_OF_BUSIEST_DAY).toInt())

    fun filmsOn(day: LocalDate): Int = filmsPerDay[day] ?: 0

    fun isRegular(day: LocalDate): Boolean = filmsOn(day) >= minFilms

    /**
     * The last day of the unbroken run of regular days that starts on [today] or, if today is thin
     * because its started shows are gone, on the day after. A busy presale day weeks later doesn't
     * extend it. Null if no run starts by tomorrow.
     */
    fun horizon(today: LocalDate): LocalDate? {
        val start = listOf(today, today.nextDay()).firstOrNull(::isRegular) ?: return null
        // generateSequence walks day by day; takeWhile stops at the first day that isn't regular,
        // which always comes, because only the finitely many listed days can be regular.
        return generateSequence(start) { it.nextDay() }.takeWhile(::isRegular).last()
    }

    /** Why [day] doesn't count as a program day, for a `NotYetPublished` reason. */
    fun thinDayReason(day: LocalDate): String =
        "${filmsOn(day)} films on $day, a regular program day has at least $minFilms: only presales and events are out"

    companion object {
        const val MIN_FILMS = 4
        private const val SHARE_OF_BUSIEST_DAY = 1.0 / 3

        /** Counts the distinct films per day of [items]. */
        fun <T> of(items: Iterable<T>, day: (T) -> LocalDate, film: (T) -> Any): RegularDays =
            RegularDays(items.groupBy(day).mapValues { (_, onDay) -> onDay.distinctBy(film).size })

        private fun LocalDate.nextDay(): LocalDate = plus(1, DateTimeUnit.DAY)
    }
}
