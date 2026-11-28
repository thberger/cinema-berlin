package berlin.cinema.sources.berlinde

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.format.char

/** The date cell of a program row, e.g. `Sa, 28.11.26`. */
internal data class RowDate(val date: LocalDate, val weekdayMatches: Boolean) {

    companion object {
        private val pattern = Regex("""(Mo|Di|Mi|Do|Fr|Sa|So), (\d{2}\.\d{2}\.\d{2})""")

        private val germanWeekdays = mapOf(
            "Mo" to DayOfWeek.MONDAY,
            "Di" to DayOfWeek.TUESDAY,
            "Mi" to DayOfWeek.WEDNESDAY,
            "Do" to DayOfWeek.THURSDAY,
            "Fr" to DayOfWeek.FRIDAY,
            "Sa" to DayOfWeek.SATURDAY,
            "So" to DayOfWeek.SUNDAY,
        )

        /**
         * Returns null if [text] is not a date cell or not a real date.
         *
         * The year has only two digits. `yearTwoDigits(baseYear)` reads them as a year in
         * `baseYear..baseYear + 99`; with the base 50 years before [today], that is the year nearest to
         * today. So a film week that crosses New Year ("Fr, 01.01.27" seen on 30.12.2026) gets the next year.
         */
        fun parse(text: String, today: LocalDate): RowDate? {
            val match = pattern.matchEntire(text.trim()) ?: return null
            val (weekday, digits) = match.destructured
            val format = LocalDate.Format {
                day(); char('.'); monthNumber(); char('.'); yearTwoDigits(baseYear = today.year - 50)
            }
            val date = format.parseOrNull(digits) ?: return null
            return RowDate(date, weekdayMatches = date.dayOfWeek == germanWeekdays[weekday])
        }
    }
}

/** One entry of a row's times cell, e.g. `20:00 (OmU)`. [suffix] is the bracket content, or null if there is none. */
internal data class TimeEntry(val time: LocalTime, val suffix: String?) {

    companion object {
        private val pattern = Regex("""(\d{2}:\d{2})(?: \(([^)]+)\))?""")
        private val timeFormat = LocalTime.Format { hour(); char(':'); minute() }

        /** Splits a times cell like `12:30 (OmU), 20:00 (OmU)` into its entries; unreadable ones are reported to [onUnreadable]. */
        fun parseCell(text: String, onUnreadable: (String) -> Unit): List<TimeEntry> =
            text.split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .mapNotNull { entry -> parse(entry).also { if (it == null) onUnreadable(entry) } }

        fun parse(text: String): TimeEntry? {
            val match = pattern.matchEntire(text) ?: return null
            val time = timeFormat.parseOrNull(match.groupValues[1]) ?: return null
            // groups[2] is null when the optional "(…)" part didn't match; groupValues[2] would be "".
            return TimeEntry(time, suffix = match.groups[2]?.value?.trim())
        }
    }
}
