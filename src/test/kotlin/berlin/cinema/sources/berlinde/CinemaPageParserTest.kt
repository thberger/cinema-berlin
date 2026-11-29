package berlin.cinema.sources.berlinde

import berlin.cinema.domain.Version
import berlin.cinema.testsupport.FixtureTime
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CinemaPageParserTest {

    private fun parse(html: String) = CinemaPageParser.parse(html, FixtureTime.TODAY)

    private fun CinemaPage.on(date: LocalDate) = screenings.filter { it.start.date == date }

    @Test
    fun `the search form gives the published days, today to the end of the film week`() {
        val page = parse(BerlinDePages.fsk)

        assertEquals(LocalDate(2026, 11, 28)..LocalDate(2026, 12, 2), page.publishedDays)
    }

    @Test
    fun `fsk - multi-time cells become one screening per time, each with its own version`() {
        val page = parse(BerlinDePages.fsk)

        assertTrue(page.hasProgramBlock)
        assertEquals(25, page.screenings.size)
        assertEquals(8, page.on(FixtureTime.TODAY).size)
        assertEquals(8, page.on(FixtureTime.TOMORROW).size)
        assertEquals(emptyList(), page.warnings)

        val paralleleLeben = page.on(FixtureTime.TODAY).filter { it.filmId == "317641" }
        assertEquals(listOf("12:30", "20:00"), paralleleLeben.map { it.start.time.toString() })
        assertEquals(setOf(Version.OmU), paralleleLeben.map { it.version }.toSet())
        assertEquals(setOf("OmU"), paralleleLeben.map { it.rawVersion }.toSet())
        assertEquals(FilmTitle("Parallele Leben", is3D = false), paralleleLeben.first().title)

        // No suffix means the German version.
        val tunUndLassen = page.on(FixtureTime.TODAY).single { it.filmId == "317644" }
        assertEquals(Version.DF, tunUndLassen.version)
        assertEquals(null, tunUndLassen.rawVersion)
    }

    @Test
    fun `Zoo Palast - several rows per day for one film, one per version`() {
        val page = parse(BerlinDePages.zooPalast)

        assertEquals(101, page.screenings.size)
        assertEquals(30, page.on(FixtureTime.TODAY).size)

        val panemToday = page.on(FixtureTime.TODAY).filter { it.filmId == "317282" }
            .map { it.start.time.toString() to it.version }
        assertEquals(
            listOf("13:00" to Version.DF, "20:30" to Version.DF, "22:40" to Version.DF, "11:00" to Version.OV, "16:45" to Version.OV, "22:40" to Version.OV),
            panemToday,
        )
        assertEquals(11, page.screenings.count { it.version == Version.OV })
    }

    @Test
    fun `a repeated row is counted once, the same time in another version is not`() {
        val withRepeatedRow = BerlinDePages.zooPalast.editedHtml {
            val firstPanemRow = select("li:has(a[href*=filmdetail.php/317282/]) tbody > tr").first()
            firstPanemRow?.after(firstPanemRow.outerHtml())
        }
        assertEquals(2, Regex("""<td>13:00, 20:30, 22:40</td>""").findAll(withRepeatedRow).count(), "the row is repeated")

        val page = parse(withRepeatedRow)

        assertEquals(30, page.on(FixtureTime.TODAY).size)
        assertEquals(2, page.on(FixtureTime.TODAY).count { it.filmId == "317282" && it.start.time.toString() == "22:40" })
    }

    @Test
    fun `a 3D title is its own film with the flag set and the plain display title`() {
        val page = parse(BerlinDePages.zooPalast)

        val wieVerhext = page.screenings.filter { it.title.display == "Wie verhext" }.groupBy({ it.filmId }, { it.title.is3D })

        assertEquals(setOf("317714", "318215"), wieVerhext.keys)
        assertEquals(setOf(false), wieVerhext.getValue("317714").toSet())
        assertEquals(setOf(true), wieVerhext.getValue("318215").toSet())
    }

    @Test
    fun `Babylon Kreuzberg - DFmEnglU cells map to DFmeU, the DFmenglU title suffix is stripped`() {
        val page = parse(BerlinDePages.babylonKreuzberg)

        val blutgraefin = page.screenings.filter { it.filmId == "316122" }

        assertEquals(4, blutgraefin.size)
        assertEquals(setOf(FilmTitle("Die Blutgräfin", is3D = false)), blutgraefin.map { it.title }.toSet())
        assertEquals(setOf(Version.DFmeU), blutgraefin.map { it.version }.toSet())
        assertEquals(setOf("DFmEnglU"), blutgraefin.map { it.rawVersion }.toSet())
        assertEquals(9, page.screenings.count { it.version == Version.DFmeU })
    }

    @Test
    fun `Babylon Mitte - a year in brackets stays in the title, entities are unescaped`() {
        val page = parse(BerlinDePages.babylonMitte)

        val goldrausch = page.screenings.single { it.filmId == "10801" }

        assertEquals("Goldrausch (1925)", goldrausch.title.display)
        assertEquals(LocalDateTime(2026, 11, 29, 18, 0), goldrausch.start)
        assertEquals(Version.OmU, goldrausch.version)
        assertEquals(Version.OmeU, page.screenings.single { it.filmId == "11999" }.version)
    }

    @Test
    fun `Cubix - the chain ticket link before the film link doesn't hide the film ID`() {
        val page = parse(BerlinDePages.cubix)

        assertEquals(164, page.screenings.size)
        assertEquals(45, page.on(FixtureTime.TODAY).size)
        val starlight = page.screenings.single { it.filmId == "317645" }
        assertEquals("Andrew Lloyd Webber's Starlight Express - Live On Stage", starlight.title.display)
        assertTrue(page.screenings.all { it.filmId.all(Char::isDigit) })
    }

    @Test
    fun `MC Templin - today is simply absent`() {
        val page = parse(BerlinDePages.templinClosedToday)

        assertEquals(emptyList(), page.on(FixtureTime.TODAY))
        assertEquals(3, page.on(FixtureTime.TOMORROW).size)
    }

    @Test
    fun `a page without the program block has no screenings, although it links to films elsewhere`() {
        val withoutProgram = BerlinDePages.fsk.editedHtml { select("div.modul-accordion").remove() }
        assertTrue("filmdetail.php/" in withoutProgram, "the teasers outside the block still link to films")

        val page = parse(withoutProgram)

        assertFalse(page.hasProgramBlock)
        assertEquals(emptyList(), page.screenings)
        assertEquals(LocalDate(2026, 12, 2), page.publishedDays?.endInclusive)
    }

    @Test
    fun `a time after a later one in the same cell has passed midnight and moves to the next day`() {
        val lateNight = BerlinDePages.fsk.editedHtml {
            val cells = select("div.modul-accordion tbody > tr").first()?.select("td")
            cells?.get(0)?.text("Sa, 28.11.26")
            cells?.get(1)?.text("20:00 (OmU), 22:30 (OmU), 00:15 (OmU)")
        }

        val page = parse(lateNight)

        val moved = page.screenings.single { it.start.time.toString() == "00:15" }
        assertEquals(LocalDateTime(2026, 11, 29, 0, 15), moved.start)
        assertEquals(Version.OmU, moved.version)
        assertEquals(emptyList(), page.warnings)
    }

    @Test
    fun `a row that starts with an early-morning time stays on its day, with a warning`() {
        val early = BerlinDePages.fsk.editedHtml {
            val cells = select("div.modul-accordion tbody > tr").first()?.select("td")
            cells?.get(0)?.text("Sa, 28.11.26")
            cells?.get(1)?.text("00:15 (OmU)")
        }

        val page = parse(early)

        assertEquals(LocalDateTime(2026, 11, 28, 0, 15), page.screenings.single { it.start.time.toString() == "00:15" }.start)
        assertTrue(page.warnings.single().contains("after-midnight show"), page.warnings.toString())
    }

    @Test
    fun `unknown suffixes and wrong weekdays are kept, with a warning`() {
        val odd = BerlinDePages.fsk.editedHtml {
            val firstRow = select("div.modul-accordion tbody > tr").first()
            firstRow?.select("td")?.get(0)?.text("So, 28.11.26")
            firstRow?.select("td")?.get(1)?.text("15:30 (engl. OF)")
        }

        val page = parse(odd)

        val butterfly = page.screenings.first { it.filmId == "317279" }
        assertEquals(LocalDateTime(2026, 11, 28, 15, 30), butterfly.start)
        assertEquals(Version.Unknown("engl. OF"), butterfly.version)
        assertEquals("engl. OF", butterfly.rawVersion)
        assertEquals(2, page.warnings.size, page.warnings.toString())
    }
}
