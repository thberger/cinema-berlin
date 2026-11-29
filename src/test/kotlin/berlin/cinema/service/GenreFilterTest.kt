package berlin.cinema.service

import berlin.cinema.domain.SourceId
import berlin.cinema.service.GenreVerdict.Exclude
import berlin.cinema.service.GenreVerdict.Keep
import berlin.cinema.service.GenreVerdict.Unclear
import berlin.cinema.testsupport.showtime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class GenreFilterTest {

    private val horrorRules = GenreRules(
        mapOf(
            "Horror" to GenreTermRules(
                synonyms = listOf("grusel"),
                related = listOf("thriller", "mystery"),
                always = listOf("Die Nacht der lebenden Toten (1968)"),
                never = listOf("Shaun of the Dead"),
            ),
        ),
    )

    /** Showings at a Yorck cinema (kant-kino), a UCI one and a berlin.de-only one (fsk). */
    private val showings = listOf(
        showtime("kant-kino", "Die Tribute von Panem", "2026-11-28T20:00", genres = setOf("Science Fiction", "Horror", "Action")),
        showtime("uci-luxe-mercedes-platz", "Weapons", "2026-11-28T20:00", genres = setOf("Horrorfilm", "Thriller")),
        showtime("fsk", "Weapons!", "2026-11-28T21:00", genres = setOf("Thriller")),
        showtime("fsk", "Bugonia", "2026-11-28T21:00", genres = setOf("Thriller")),
        showtime("uci-luxe-mercedes-platz", "Die Spur", "2026-11-28T21:00", genres = setOf("Thriller")),
        showtime("fsk", "Die Spur", "2026-11-28T22:00", genres = setOf("Thriller")),
        showtime("fsk", "Sneak Preview", "2026-11-28T22:00"),
        showtime("fsk", "The Rocky Horror Picture Show", "2026-11-28T23:00", genres = setOf("Musical")),
        showtime("fsk", "Das Haus am Moor", "2026-11-28T23:00", genres = setOf("Gruselfilm")),
        showtime("kant-kino", "Shaun of the Dead", "2026-11-28T23:00", genres = setOf("Horror", "Komödie")),
        showtime("fsk", "Die Nacht der lebenden Toten", "2026-11-28T23:00", genres = setOf("Klassiker")),
        showtime("fsk", "Zoomania 2", "2026-11-28T18:00", genres = setOf("Kinderfilm", "Trickfilm")),
    )

    private fun filter(vararg terms: String, rules: GenreRules = horrorRules) =
        GenreFilter(terms.toSet(), rules, TitleGenres.of(showings.asSequence()))

    @Test
    fun `secondary genres count, as part of the genre name`() {
        assertEquals(Exclude("genre 'Horror' (www.yorck.de)"), filter("horror").verdictFor("Die Tribute von Panem"))
        assertEquals(Exclude("genre 'Horrorfilm' (www.uci-kinowelt.de)"), filter("horror").verdictFor("Weapons"))
    }

    @Test
    fun `a berlin de film gets the genres a chain lists for the same title`() {
        // berlin.de alone says "Thriller"; UCI lists the same film as horror.
        assertEquals(Exclude("genre 'Horrorfilm' (www.uci-kinowelt.de)"), filter("horror").verdictFor("Weapons!"))
    }

    @Test
    fun `the override lists win over the sources`() {
        assertEquals(Keep, filter("horror").verdictFor("Shaun of the Dead"))
        assertEquals(Exclude("always excluded as 'horror' (genre-rules.yaml)"), filter("horror").verdictFor("Die Nacht der lebenden Toten"))
    }

    @Test
    fun `synonyms count like the term`() {
        assertEquals(Exclude("genre 'Gruselfilm' (www.berlin.de)"), filter("horror").verdictFor("Das Haus am Moor"))
    }

    @Test
    fun `doubtful films stay in, with the reason`() {
        assertEquals(Unclear(listOf("no source gives a genre")), filter("horror").verdictFor("Sneak Preview"))
        assertEquals(
            Unclear(listOf("title mentions 'horror', but no source lists it as a genre")),
            filter("horror").verdictFor("The Rocky Horror Picture Show"),
        )
        assertEquals(Unclear(listOf("only berlin.de's single genre is known: 'Thriller'")), filter("horror").verdictFor("Bugonia"))
    }

    @Test
    fun `a related genre is no doubt when a chain lists the film's genres too`() {
        assertEquals(Keep, filter("horror").verdictFor("Die Spur"))
    }

    @Test
    fun `without terms the filter keeps everything and doubts nothing`() {
        assertEquals(Keep, filter().verdictFor("Weapons"))
        assertEquals(Keep, filter().verdictFor("Sneak Preview"))
    }

    @Test
    fun `any excluded term excludes, and the same doubt is reported once`() {
        val filter = filter("horror", "kinderfilm")

        assertEquals(Exclude("genre 'Kinderfilm' (www.berlin.de)"), filter.verdictFor("Zoomania 2"))
        assertEquals(Unclear(listOf("no source gives a genre")), filter.verdictFor("Sneak Preview"))
    }

    @Test
    fun `terms without rules match plainly, and rules for another term don't apply`() {
        assertEquals(Keep, filter("kinderfilm").verdictFor("Bugonia"))
        assertEquals(Keep, filter("horror", rules = GenreRules.NONE).verdictFor("Bugonia"))
        assertEquals(Exclude("genre 'Horror' (www.yorck.de)"), filter("HORROR", rules = GenreRules.NONE).verdictFor("Shaun of the Dead"))
    }

    @Test
    fun `the genres of a title come from every source that lists it`() {
        val genres = TitleGenres.of(showings.asSequence()).of("weapons")

        assertEquals(mapOf("Horrorfilm" to setOf(SourceId.UCI), "Thriller" to setOf(SourceId.UCI, SourceId.BERLIN_DE)), genres)
    }

    @Test
    fun `a title can't be both always and never excluded`() {
        val error = assertFailsWith<IllegalArgumentException> { GenreTermRules(always = listOf("Alien"), never = listOf("ALIEN")) }
        assertEquals("Titles listed as both always and never excluded: alien", error.message)
    }
}
