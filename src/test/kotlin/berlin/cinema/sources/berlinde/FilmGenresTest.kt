package berlin.cinema.sources.berlinde

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FilmGenresTest {

    @Test
    fun `the film page has exactly one genre, without the trailing nbsp`() {
        assertEquals("Action", FilmPageParser.genre(BerlinDePages.filmPanem))
        assertEquals("Stummfilm", FilmPageParser.genre(BerlinDePages.filmGoldrausch))
    }

    @Test
    fun `an event page without a genre has none`() {
        assertNull(FilmPageParser.genre(BerlinDePages.filmFestivalWithoutGenre))
        assertNull(FilmPageParser.genre("<html><body><p>nothing here</p></body></html>"))
    }

    @Test
    fun `answers are cached, including no genre, failures are retried`() = runTest {
        val site = FakeBerlinDe()
            .film("317282", BerlinDePages.filmPanem)
            .film("318391", BerlinDePages.filmFestivalWithoutGenre)
        val cache = FilmGenreCache(site.client, maxNewPagesPerFetch = 10)
        val warnings = mutableListOf<String>()

        val first = cache.genresFor(listOf("317282", "318391", "404404"), warnings::add)
        val second = cache.genresFor(listOf("317282", "318391", "404404"), warnings::add)

        val expected = mapOf("317282" to setOf("Action"), "318391" to emptySet(), "404404" to emptySet())
        assertEquals(expected, first)
        assertEquals(expected, second)
        assertEquals(
            listOf("317282", "318391", "404404", "404404").map(BerlinDeUrls::filmPage),
            site.requests,
        )
        assertEquals(2, warnings.size)
        assertTrue(warnings.all { "404404" in it && "HTTP 404" in it }, warnings.toString())
    }

    @Test
    fun `at most the configured number of new film pages per call`() = runTest {
        val site = FakeBerlinDe().film("317282", BerlinDePages.filmPanem)
        val cache = FilmGenreCache(site.client, maxNewPagesPerFetch = 1)
        val warnings = mutableListOf<String>()

        val genres = cache.genresFor(listOf("317282", "315936", "317282"), warnings::add)

        assertEquals(mapOf("317282" to setOf("Action"), "315936" to emptySet()), genres)
        assertEquals(listOf(BerlinDeUrls.filmPage("317282")), site.requests)
        assertEquals(1, warnings.size)
        assertTrue("limit of 1" in warnings.single(), warnings.single())
    }
}
