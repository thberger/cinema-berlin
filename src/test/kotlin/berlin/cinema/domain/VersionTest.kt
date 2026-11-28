package berlin.cinema.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VersionTest {

    @Test
    fun `common tokens map case-insensitively, with or without brackets`() {
        val cases = mapOf(
            "OmU" to Version.OmU,
            "(OmU)" to Version.OmU,
            "OMU" to Version.OmU,
            "OmeU" to Version.OmeU,
            "(OmenglU)" to Version.OmeU,
            "OV" to Version.OV,
            " (OV) " to Version.OV,
            "DF" to Version.DF,
            "(DFmEnglU)" to Version.DFmeU,
            "DFmenglU" to Version.DFmeU,
        )

        cases.forEach { (token, expected) -> assertEquals(expected, Version.fromCommonToken(token), "token '$token'") }
    }

    @Test
    fun `unknown tokens are left to the adapter`() {
        assertNull(Version.fromCommonToken("ukr."))
        assertNull(Version.fromCommonToken("3D"))
    }

    @Test
    fun `labels are short and stable`() {
        assertEquals(listOf("DF", "OmU", "OmeU", "OV", "DFmeU", "Dub (Ukrainisch)", "?"),
            listOf(Version.DF, Version.OmU, Version.OmeU, Version.OV, Version.DFmeU, Version.Dub("Ukrainisch"), Version.Unknown("x")).map { it.label })
    }
}
