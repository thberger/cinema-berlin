package berlin.cinema.sources.yorck

import berlin.cinema.domain.Version
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YorckFormatsTest {

    @Test
    fun `a single language tag gives that version, whatever event tags come with it`() {
        val cases = mapOf(
            listOf("DF") to Version.DF,
            listOf("OmU") to Version.OmU,
            listOf("OmeU") to Version.OmeU,
            listOf("OV") to Version.OV,
            listOf("DF", "KF") to Version.DF,
            listOf("OmU", "SV") to Version.OmU,
            listOf("OmeU", "Festival", "SV") to Version.OmeU,
            listOf("OV", "Creepy C") to Version.OV,
            listOf("DF", "Sneak") to Version.DF,
            listOf("DF", "Lesung", "SV") to Version.DF,
            listOf("OmU", "Mongay") to Version.OmU,
            listOf("OmeU", "InTheMood") to Version.OmeU,
        )

        cases.forEach { (formats, expected) ->
            val format = YorckFormats.classify(formats)
            assertEquals(expected, format.version, "formats $formats")
            assertFalse(format.is3D, "formats $formats")
            assertEquals(emptyList(), format.unknownTags, "formats $formats")
        }
    }

    @Test
    fun `3D is a flag next to the version`() {
        val format = YorckFormats.classify(listOf("3D", "DF"))

        assertEquals(Version.DF, format.version)
        assertTrue(format.is3D)
        assertEquals("3D,DF", format.raw)
    }

    @Test
    fun `no language tag means the version is unknown`() {
        assertEquals(Version.Unknown("Sneak"), YorckFormats.classify(listOf("Sneak")).version)
        assertEquals(Version.Unknown(""), YorckFormats.classify(emptyList()).version)
        assertNull(YorckFormats.classify(emptyList()).raw)
    }

    @Test
    fun `two different language tags make the version unknown`() {
        assertEquals(Version.Unknown("OmU,DF,SV"), YorckFormats.classify(listOf("OmU", "DF", "SV")).version)
        assertEquals(Version.Unknown("OmU,OmeU,SV"), YorckFormats.classify(listOf("OmU", "OmeU", "SV")).version)
    }

    @Test
    fun `the same language twice is still one language`() {
        assertEquals(Version.OmU, YorckFormats.classify(listOf("OmU", "omu")).version)
    }

    @Test
    fun `language tags from the site's whitelist that the shared tokens lack are mapped too`() {
        assertEquals(Version.OmU, YorckFormats.classify(listOf("OmdeU")).version)
        assertEquals(Version.DF, YorckFormats.classify(listOf("70mmDE")).version)
        assertEquals(Version.OV, YorckFormats.classify(listOf("70mmOV")).version)
    }

    @Test
    fun `unknown tags are tolerated and reported`() {
        val format = YorckFormats.classify(listOf("OmU", "Popcorn Spezial", " SV "))

        assertEquals(Version.OmU, format.version)
        assertEquals(listOf("Popcorn Spezial"), format.unknownTags)
        assertEquals("OmU,Popcorn Spezial,SV", format.raw)
    }
}
