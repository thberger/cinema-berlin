package berlin.cinema.sources.cinestar

import berlin.cinema.domain.Version
import berlin.cinema.sources.cinestar.CineStarFixtures.CUBIX
import berlin.cinema.sources.cinestar.CineStarFixtures.KULTURBRAUEREI
import berlin.cinema.sources.cinestar.CineStarFixtures.cubix
import berlin.cinema.sources.cinestar.CineStarFixtures.kulturbrauerei
import berlin.cinema.sources.cinestar.CineStarFixtures.read
import berlin.cinema.testsupport.FixtureTime.TODAY
import berlin.cinema.testsupport.FixtureTime.TOMORROW
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CineStarVersionTest {

    private val cubixToday = read(CUBIX, cubix).currentOn(TODAY)
    private val cubixTomorrow = read(CUBIX, cubix).currentOn(TOMORROW)
    private val kulturbrauereiTomorrow = read(KULTURBRAUEREI, kulturbrauerei).currentOn(TOMORROW)

    @Test
    fun `AUDIO_OV is the original version`() {
        val showtime = cubixToday.showtime("How to Rob A Bank", "22:50")

        assertEquals(Version.OV, showtime.version)
        assertEquals("AUDIO_OV,LANG_EN,OV", showtime.rawVersion)
    }

    @Test
    fun `AUDIO_OmU is the original with German subtitles`() {
        val showtime = kulturbrauereiTomorrow.showtime("I Play Rocky", "20:30")

        assertEquals(Version.OmU, showtime.version)
        assertEquals("AUDIO_OmU,LANG_EN,OV,OMU,SUBS", showtime.rawVersion)
    }

    @Test
    fun `LANG_DE alone is the German version`() {
        assertEquals(Version.DF, cubixToday.showtime("Other Mommy", "23:30").version)
    }

    @Test
    fun `OV with LANG_UK but no AUDIO tag is a Ukrainian dub, not an original`() {
        val showtime = cubixTomorrow.showtime("Wie verhext", "11:30")

        assertEquals(Version.Dub("Ukrainisch"), showtime.version)
        assertEquals("LANG_UK,OV,LANG_ALL", showtime.rawVersion)
    }

    @Test
    fun `ukr OmeU is a Ukrainian original with English subtitles, and the marker leaves the title`() {
        val showtime = cubixTomorrow.showtime("Saint Nicholas and the Lost Letter", "12:00")

        assertEquals(Version.OmeU, showtime.version)
    }

    @Test
    fun `festival events tagged only LANG_DE are unknown`() {
        val festival = kulturbrauereiTomorrow.filter { it.filmTitle.startsWith("AROUND THE WORL") }

        assertEquals(4, festival.size)
        assertTrue(festival.all { it.version == Version.Unknown("LANG_DE") }, festival.map { it.version }.toString())
    }

    @Test
    fun `events trust only AUDIO tags and name markers`() {
        // Royal Ballet: AUDIO_OmU next to LANG_DE; the AUDIO tag wins.
        assertEquals(Version.OmU, cubixTomorrow.showtime("The Royal Ballet 2026/27: Der Nussknacker", "16:30").version)
        assertEquals(Version.OV, cubixTomorrow.showtime("CineSpecial: Andrew Lloyd Webber’s Starlight Express - Live On Stage", "11:30").version)
        assertEquals(Version.Unknown("LANG_DE"), cubixTomorrow.showtime("Festtagsspaß mit Peppa - Das Kinoerlebnis", "11:50").version)
        // An event tagged only LANG_EN, but named "(OV)".
        assertEquals(Version.OV, versionOf(listOf("2D", "LANG_EN"), "Film (OV) - 05.12.2026 | 20:00 Uhr", isEvent = true))
    }

    @Test
    fun `3D is a flag, not a version`() {
        val threeD = cubixTomorrow.showtime("Wie verhext", "13:30")
        val twoD = cubixTomorrow.showtime("Wie verhext", "11:10")

        assertTrue(threeD.is3D)
        assertEquals(Version.OV, threeD.version)
        assertFalse(twoD.is3D)
        assertEquals(Version.OV, twoD.version)
    }

    @Test
    fun `contradicting or missing markers are unknown`() {
        assertEquals(Version.Unknown("AUDIO_OV,AUDIO_OmU"), versionOf(listOf("AUDIO_OV", "AUDIO_OmU"), "Film", isEvent = false))
        assertEquals(Version.Unknown("LANG_DE"), versionOf(listOf("LANG_DE"), "Film (OmU)", isEvent = false))
        assertEquals(Version.Unknown("AUDIO_XYZ"), versionOf(listOf("AUDIO_XYZ"), "Film", isEvent = false))
        assertEquals(Version.Unknown("LANG_UK,LANG_ES,OV"), versionOf(listOf("LANG_UK", "LANG_ES", "OV"), "Film", isEvent = false))
        assertEquals(Version.Unknown("Film"), versionOf(listOf("2D", "FSK_12"), "Film", isEvent = false))
    }

    @Test
    fun `other dub languages use the site's language names`() {
        assertEquals(Version.Dub("Türkisch"), versionOf(listOf("OV", "LANG_TR"), "Film", isEvent = false))
        assertEquals(Version.Dub("XX"), versionOf(listOf("OV", "LANG_XX"), "Film", isEvent = false))
    }

    @Test
    fun `titles lose version markers but keep other brackets`() {
        assertEquals("Saint Nicholas and the Lost Letter", cleanTitle("Saint Nicholas and the Lost Letter (ukr. OmeU)"))
        assertEquals("CineSpecial: Ramayana: Rise of a Legend", cleanTitle("CineSpecial: Ramayana: Rise of a Legend (Hindi OmU/OmeU)"))
        assertEquals("Emil und die Detektive (2026)", cleanTitle(" Emil und die Detektive (2026) "))
        assertEquals("Tom & Jerry", cleanTitle("Tom &amp; Jerry"))
        assertEquals("(OV)", cleanTitle("(OV)"))
    }
}
