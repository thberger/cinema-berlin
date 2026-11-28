package berlin.cinema.sources.cinestar

import berlin.cinema.testsupport.FixtureTime.NOW
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class CineStarTimeTest {

    @Test
    fun `datetime is Berlin wall-clock time with a zone abbreviation`() {
        val parsed = assertNotNull(parseCineStarDateTime("2026-11-29 13:50 CET"))

        assertEquals(LocalDateTime(2026, 11, 29, 13, 50), parsed.local)
        assertEquals(Instant.parse("2026-11-29T12:50:00Z"), parsed.instant)
        assertEquals(Instant.parse("2026-07-01T18:00:00Z"), parseCineStarDateTime("2026-07-01 20:00 CEST")?.instant)
    }

    @Test
    fun `the abbreviation tells the two 02 30 apart when summer time ends`() {
        val summer = assertNotNull(parseCineStarDateTime("2026-10-25 02:30 CEST"))
        val winter = assertNotNull(parseCineStarDateTime("2026-10-25 02:30 CET"))

        assertEquals(summer.local, winter.local)
        assertEquals(Instant.parse("2026-10-25T00:30:00Z"), summer.instant)
        assertEquals(Instant.parse("2026-10-25T01:30:00Z"), winter.instant)
    }

    @Test
    fun `without an abbreviation the Berlin zone rules apply, other shapes are rejected`() {
        assertEquals(Instant.parse("2026-11-29T12:50:00Z"), parseCineStarDateTime("2026-11-29 13:50")?.instant)
        // In the repeated hour the zone rules pick the earlier (summer-time) instant.
        assertEquals(Instant.parse("2026-10-25T00:30:00Z"), parseCineStarDateTime("2026-10-25 02:30")?.instant)
        assertNull(parseCineStarDateTime("29.11.2026 13:50"))
        assertNull(parseCineStarDateTime("2026-11-29 13:50 PST"))
        assertNull(parseCineStarDateTime(""))
    }

    @Test
    fun `presale schedules hide, grey out or release showtimes like the site does`() {
        val iceAgeStart = instant("2027-01-28 14:00 CET")
        val hideUntilMonday = ScheduleDto(datetime = "2026-11-30 12:00 CET", type = "hide_showtimes")
        val greyUntilMonday = ScheduleDto(datetime = "2026-11-30 15:00 CET", type = null)

        assertEquals(Visibility.HIDDEN, presaleVisibility(iceAgeStart, listOf(hideUntilMonday), NOW))
        assertEquals(Visibility.BOOKABLE, presaleVisibility(iceAgeStart, listOf(hideUntilMonday), instant("2026-11-30 12:00 CET")))
        assertEquals(Visibility.UNBOOKABLE, presaleVisibility(iceAgeStart, listOf(greyUntilMonday), NOW))
        assertEquals(Visibility.BOOKABLE, presaleVisibility(iceAgeStart, emptyList(), NOW))
    }

    @Test
    fun `a schedule only applies to showtimes inside its window`() {
        val dunePresale = ScheduleDto(
            datetime = "2026-12-01 00:00 CET",
            startDatetime = "2026-12-16 00:00 CET",
            endDatetime = "2026-12-23 23:59 CET",
            type = "hide_showtimes",
        )

        assertEquals(Visibility.HIDDEN, presaleVisibility(instant("2026-12-16 13:30 CET"), listOf(dunePresale), NOW))
        assertEquals(Visibility.BOOKABLE, presaleVisibility(instant("2026-12-24 13:30 CET"), listOf(dunePresale), NOW))
        assertEquals(Visibility.BOOKABLE, presaleVisibility(instant("2026-12-15 13:30 CET"), listOf(dunePresale), NOW))
    }

    private fun instant(raw: String): Instant = assertNotNull(parseCineStarDateTime(raw)).instant
}
