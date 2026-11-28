package berlin.cinema.sources.yorck

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/** How a Yorck snapshot relates to one requested date. */
internal sealed interface DayCoverage {
    /** The snapshot verifiably has this date's program: each cinema with data gets `Current`, possibly empty. */
    data object Covered : DayCoverage

    /** The date lies after the regular program (typically Thursday, before the new film week is out). */
    data class NotYetPublished(val reason: String) : DayCoverage

    /** The snapshot can't vouch for the date, e.g. a day that is already over when it was generated. */
    data class NotVerifiable(val reason: String) : DayCoverage
}

/**
 * Decides which dates a Yorck `/filme` snapshot verifiably covers (yorck.md §4 and §7).
 *
 * The snapshot lists every session that hadn't started when the page was generated, up to months
 * ahead, but the full program only to the end of the current film week (Thursday–Wednesday).
 * Later days only carry a few presales and specials (on 28.11.: full days 29.11.–02.12. with all
 * 14 cinemas, after that at most 7 cinemas and 9 sessions a day).
 *
 * The rule:
 * - A *regular program day* is a day on which at least half of the cinemas that appear anywhere
 *   in the snapshot have a session.
 * - The *horizon* is the last day of the unbroken run of regular days that starts on the snapshot
 *   day or the day after. The snapshot day itself may be thin, because started shows are dropped,
 *   so late in the evening the run starts tomorrow. A busy presale day weeks ahead doesn't extend it.
 * - Snapshot day ≤ date ≤ horizon → [DayCoverage.Covered]. An empty list for a cinema is then
 *   genuine (no more shows today, or closed), because the source contains every session that
 *   hadn't started yet. Exception: a cinema without a single session anywhere in the snapshot
 *   gets `Stale` ([cinemasWithSessions]), because then its data is missing, not its shows.
 * - Date after the horizon → [DayCoverage.NotYetPublished].
 * - Date before the snapshot day → [DayCoverage.NotVerifiable]: its shows are gone from the source.
 *   So is the snapshot day itself if no regular run starts by the next day (e.g. Wednesday night
 *   before the next week is out), since nothing then shows that the program is complete.
 *
 * @property snapshotDay Berlin date on which the snapshot was generated (`Date` − `Age` header, else the fetch time).
 * @property horizon last day of the regular program, or null if there is no regular run.
 */
internal data class YorckCoverage(
    val snapshotDay: LocalDate,
    val horizon: LocalDate?,
    /** Vista IDs of all cinemas with at least one session anywhere in the snapshot. */
    val cinemasWithSessions: Set<String>,
) {

    fun forDate(date: LocalDate): DayCoverage = when {
        date < snapshotDay ->
            DayCoverage.NotVerifiable("Yorck only lists shows that start after its snapshot of $snapshotDay")
        horizon != null && date <= horizon -> DayCoverage.Covered
        date == snapshotDay ->
            DayCoverage.NotVerifiable("the Yorck snapshot shows no regular program from $snapshotDay on")
        horizon == null ->
            DayCoverage.NotYetPublished("the Yorck snapshot of $snapshotDay shows no regular program yet")
        else -> DayCoverage.NotYetPublished("Yorck's regular program currently ends on $horizon")
    }

    companion object {
        /** Share of the snapshot's cinemas that must play on a day for it to count as a regular program day. */
        private const val REGULAR_DAY_CINEMA_SHARE = 0.5

        fun from(sessions: List<YorckSession>, snapshotDay: LocalDate): YorckCoverage {
            val cinemasByDay: Map<LocalDate, Set<String>> = sessions
                .groupBy({ it.start.date }, { it.cinemaVistaId })
                .mapValues { (_, cinemas) -> cinemas.toSet() }
            val allCinemas = sessions.mapTo(mutableSetOf()) { it.cinemaVistaId }
            val minCinemas = maxOf(1.0, allCinemas.size * REGULAR_DAY_CINEMA_SHARE)

            fun isRegular(day: LocalDate) = cinemasByDay[day].orEmpty().size >= minCinemas

            val runStart = listOf(snapshotDay, snapshotDay.nextDay()).firstOrNull(::isRegular)
            // generateSequence walks day by day; takeWhile stops at the first day that isn't regular.
            val horizon = runStart?.let { start -> generateSequence(start) { it.nextDay() }.takeWhile(::isRegular).last() }
            return YorckCoverage(snapshotDay, horizon, allCinemas)
        }

        private fun LocalDate.nextDay(): LocalDate = plus(1, DateTimeUnit.DAY)
    }
}
