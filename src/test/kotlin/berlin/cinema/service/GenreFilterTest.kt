package berlin.cinema.service

import berlin.cinema.domain.SourceId
import berlin.cinema.service.GenreReason.AlwaysExcluded
import berlin.cinema.service.GenreReason.NoGenreKnown
import berlin.cinema.service.GenreReason.OnlyBerlinDeGenre
import berlin.cinema.service.GenreReason.SourceGenre
import berlin.cinema.service.GenreReason.TitleMentions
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
        assertEquals(Exclude(SourceGenre("horror", "Horror", setOf(SourceId.YORCK))), filter("horror").verdictFor("Die Tribute von Panem"))
        assertEquals(Exclude(SourceGenre("horror", "Horrorfilm", setOf(SourceId.UCI))), filter("horror").verdictFor("Weapons"))
    }

    @Test
    fun `a berlin de film gets the genres a chain lists for the same title`() {
        // berlin.de alone says "Thriller"; UCI lists the same film as horror.
        assertEquals(Exclude(SourceGenre("horror", "Horrorfilm", setOf(SourceId.UCI))), filter("horror").verdictFor("Weapons!"))
    }

    @Test
    fun `the override lists win over the sources`() {
        assertEquals(Keep, filter("horror").verdictFor("Shaun of the Dead"))
        assertEquals(Exclude(AlwaysExcluded("horror")), filter("horror").verdictFor("Die Nacht der lebenden Toten"))
    }

    @Test
    fun `synonyms count like the term`() {
        assertEquals(Exclude(SourceGenre("horror", "Gruselfilm", setOf(SourceId.BERLIN_DE))), filter("horror").verdictFor("Das Haus am Moor"))
    }

    @Test
    fun `doubtful films stay in, with the reason`() {
        assertEquals(Unclear(listOf(NoGenreKnown)), filter("horror").verdictFor("Sneak Preview"))
        assertEquals(Unclear(listOf(TitleMentions("horror"))), filter("horror").verdictFor("The Rocky Horror Picture Show"))
        assertEquals(Unclear(listOf(OnlyBerlinDeGenre("Thriller"))), filter("horror").verdictFor("Bugonia"))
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

        assertEquals(Exclude(SourceGenre("kinderfilm", "Kinderfilm", setOf(SourceId.BERLIN_DE))), filter.verdictFor("Zoomania 2"))
        assertEquals(Unclear(listOf(NoGenreKnown)), filter.verdictFor("Sneak Preview"))
    }

    @Test
    fun `terms without rules match plainly, and rules for another term don't apply`() {
        assertEquals(Keep, filter("kinderfilm").verdictFor("Bugonia"))
        assertEquals(Keep, filter("horror", rules = GenreRules.NONE).verdictFor("Bugonia"))
        assertEquals(Exclude(SourceGenre("horror", "Horror", setOf(SourceId.YORCK))), filter("HORROR", rules = GenreRules.NONE).verdictFor("Shaun of the Dead"))
    }

    @Test
    fun `every reason also reads as an English sentence`() {
        assertEquals("genre 'Horror' from Yorck, berlin.de", SourceGenre("horror", "Horror", setOf(SourceId.BERLIN_DE, SourceId.YORCK)).message)
        assertEquals("only berlin.de's single genre is known: 'Thriller'", OnlyBerlinDeGenre("Thriller").message)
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
