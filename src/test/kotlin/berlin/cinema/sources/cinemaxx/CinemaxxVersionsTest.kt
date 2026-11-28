package berlin.cinema.sources.cinemaxx

import berlin.cinema.domain.Version
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CinemaxxVersionsTest {

    private fun language(value: String) = AttributeDto(value = value, attributeType = "Language")
    private fun session(value: String) = AttributeDto(value = value, attributeType = "Session")
    private fun special(value: String) = AttributeDto(value = value, attributeType = "Session_Special")
    private fun movie(value: String) = AttributeDto(value = value, attributeType = "Movie")

    private fun versionOf(vararg attributes: AttributeDto): Version = attributes.toList().toSessionFormat().version

    @Test
    fun `german is DF, english is OV`() {
        assertEquals(Version.DF, versionOf(language("german"), session("single-seat")))
        assertEquals(Version.OV, versionOf(language("english"), session("single-seat")))
    }

    @Test
    fun `english subtitles with an original language are OmeU`() {
        assertEquals(Version.OmeU, versionOf(language("englische-untertitel"), language("telugu")))
        assertEquals(Version.OmeU, versionOf(movie("Community Screening"), language("englische-untertitel"), language("arabisch")))
    }

    @Test
    fun `om-u is OmU`() {
        assertEquals(Version.OmU, versionOf(session("om-u")))
        assertEquals(Version.OmU, versionOf(language("hindi"), session("om-u")))
    }

    @Test
    fun `german plus om-u is OmU, because german names the subtitle language there`() {
        val format = listOf(movie("Community Screening"), language("german"), session("single-seat"), session("om-u")).toSessionFormat()

        assertEquals(Version.OmU, format.version)
        assertEquals("german,om-u", format.raw, "raw markers keep the double tagging visible")
    }

    @Test
    fun `contradicting or incomplete markers are Unknown with the raw values`() {
        assertEquals(Version.Unknown("german,english"), versionOf(language("german"), language("english")))
        assertEquals(Version.Unknown("om-u,englische-untertitel,telugu"),
            versionOf(session("om-u"), language("englische-untertitel"), language("telugu")))
        assertEquals(Version.Unknown("englische-untertitel"), versionOf(language("englische-untertitel")))
        assertEquals(Version.Unknown("german,englische-untertitel"), versionOf(language("german"), language("englische-untertitel")))
        assertEquals(Version.Unknown("telugu"), versionOf(language("telugu")), "an original language without subtitles is not seen at 1107")
    }

    @Test
    fun `no language attribute at all is Unknown`() {
        val format = listOf(session("single-seat")).toSessionFormat()

        assertEquals(Version.Unknown("no language attribute"), format.version)
        assertNull(format.raw)
    }

    @Test
    fun `3d sets the flag and is not a version`() {
        val threeD = listOf(special("3d"), language("german"), session("single-seat")).toSessionFormat()
        val flat = listOf(language("german")).toSessionFormat()

        assertTrue(threeD.is3D)
        assertEquals(Version.DF, threeD.version)
        assertFalse(flat.is3D)
    }

    @Test
    fun `unknown attributes are tolerated and kept in the raw markers`() {
        val format = listOf(language("german"), session("laser-projektion"), AttributeDto(value = "brandneu", attributeType = null))
            .toSessionFormat()

        assertEquals(Version.DF, format.version)
        assertEquals("german,laser-projektion,brandneu", format.raw)
    }

    @Test
    fun `matching ignores case and surrounding spaces`() {
        assertEquals(Version.DF, versionOf(language(" German ")))
        assertEquals(Version.OmU, versionOf(session("OM-U")))
        assertTrue(listOf(special("3D"), language("german")).toSessionFormat().is3D)
    }

    @Test
    fun `raw markers skip single-seat and the film-level Movie attributes`() {
        val format = listOf(movie("oper"), language("english"), session("single-seat"), session("atmos"), session("epic")).toSessionFormat()

        assertEquals("english,atmos,epic", format.raw)
    }
}
