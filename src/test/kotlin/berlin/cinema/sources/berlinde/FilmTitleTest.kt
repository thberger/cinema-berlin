package berlin.cinema.sources.berlinde

import kotlin.test.Test
import kotlin.test.assertEquals

class FilmTitleTest {

    @Test
    fun `a trailing known version token is stripped, other brackets stay`() {
        val cases = mapOf(
            "Goldrausch (1925) (OmU)" to "Goldrausch (1925)",
            "Raumgeben (7) (OV)" to "Raumgeben (7)",
            "Nosferatu - Eine Symphonie des Grauens (1921) (OmenglU)" to "Nosferatu - Eine Symphonie des Grauens (1921)",
            "Die Blutgräfin (DFmenglU)" to "Die Blutgräfin",
            "Parallele Leben (omu)" to "Parallele Leben",
            "Goldrausch (1925)" to "Goldrausch (1925)",
            "Japan #3" to "Japan #3",
            "  Wild Horse Nine  " to "Wild Horse Nine",
        )

        cases.forEach { (raw, expected) -> assertEquals(FilmTitle(expected, is3D = false), FilmTitle.parse(raw), "'$raw'") }
    }

    @Test
    fun `only one trailing version token is stripped`() {
        assertEquals("Film (OmU)", FilmTitle.parse("Film (OmU) (OV)").display)
    }

    @Test
    fun `a trailing 3D becomes the flag`() {
        assertEquals(FilmTitle("Wie verhext", is3D = true), FilmTitle.parse("Wie verhext 3D"))
        assertEquals(FilmTitle("Antarctica", is3D = true), FilmTitle.parse("Antarctica 3D (OV)"))
        assertEquals(FilmTitle("3D-Drucker", is3D = false), FilmTitle.parse("3D-Drucker"))
    }
}
