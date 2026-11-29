package berlin.cinema.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GenreRulesLoaderTest {

    @Test
    fun `the shipped genre-rules yaml loads`() {
        val horror = GenreRulesLoader.loadDefault().forTerm("Horror")

        assertTrue("grusel" in horror.synonyms)
        assertTrue("thriller" in horror.related)
    }

    @Test
    fun `titles are normalised as they are read`() {
        val rules = GenreRulesLoader.parse(
            """
            horror:
              always: ["Nosferatu (2024)"]
              never: ["Shaun of the Dead"]
            """.trimIndent(),
        )

        assertEquals(setOf("nosferatu"), rules.forTerm("horror").always)
        assertEquals(setOf("shaun of the dead"), rules.forTerm("horror").never)
        assertEquals(emptySet(), rules.forTerm("kinderfilm").always)
    }

    @Test
    fun `a title in both lists names the term`() {
        val error = assertFailsWith<IllegalArgumentException> {
            GenreRulesLoader.parse("horror:\n  always: [Alien]\n  never: [alien]")
        }
        assertEquals("genre-rules.yaml, 'horror': Titles listed as both always and never excluded: alien", error.message)
    }

    @Test
    fun `a misspelt key fails instead of being ignored`() {
        val error = assertFails { GenreRulesLoader.parse("horror:\n  alway: [Alien]") }
        assertTrue("alway" in error.message.orEmpty(), error.message)
    }
}
