package berlin.cinema.service

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FilmTextTest {

    @Test
    fun `normalising lowercases, transliterates umlauts, drops accents and apostrophes, and evens out punctuation`() {
        assertEquals("freddys naechte teil 2", FilmText.normalize("Freddy’s Nächte – Teil 2"))
        assertEquals("cafe ole", FilmText.normalize("  Café Olé!  "))
        assertEquals("strasse strasse", FilmText.normalize("STRASSE / Straße"))
        // "a" followed by a combining diaeresis is the same "ä" as the precomposed one.
        assertEquals("maedchen", FilmText.normalize("Mädchen"))
    }

    @Test
    fun `a title key ignores a trailing year in brackets and the sources' punctuation`() {
        assertEquals(FilmText.titleKey("Goldrausch"), FilmText.titleKey("Goldrausch (1925)"))
        assertEquals(FilmText.titleKey("Die Tribute von Panem: Sunrise"), FilmText.titleKey("Die Tribute von Panem – Sunrise"))
        assertEquals("blade runner 2049", FilmText.titleKey("Blade Runner 2049"))
    }

    @Test
    fun `a film matches as a substring, word by word, or with a few typos in longer words`() {
        assertTrue(FilmText.matchesFilm("Die Tribute von Panem – Sunrise on the Reaping", "panem"))
        assertTrue(FilmText.matchesFilm("Die Tribute von Panem – Sunrise on the Reaping", "sunrise tribute"))
        assertTrue(FilmText.matchesFilm("Nosferatu – Der Untote", "nosfertau"))
        assertTrue(FilmText.matchesFilm("Nosferatu – Der Untote", "nosf"))
        assertTrue(FilmText.matchesFilm("Das Mädchen mit der Nadel", "madchen nadel"))
        assertTrue(FilmText.matchesFilm("Das Mädchen mit der Nadel", "  "))

        assertFalse(FilmText.matchesFilm("June", "dune"), "no typos in short words")
        assertFalse(FilmText.matchesFilm("Nosferatu – Der Untote", "nosferatu vampir"), "every word must match")
    }

    @Test
    fun `the edit distance counts a swap of two neighbouring letters as one edit`() {
        assertEquals(1, FilmText.editDistance("fertau", "feratu"))
        assertEquals(3, FilmText.editDistance("kitten", "sitting"))
        assertEquals(4, FilmText.editDistance("", "dune"))
    }
}
