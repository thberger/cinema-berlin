package berlin.cinema.sources.uci

import berlin.cinema.domain.Version
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UciVersionMarkersTest {

    @Test
    fun `the language token decides the version and no token means DF`() {
        val cases = mapOf(
            "ov|2d|465" to Version.OV,
            "omu|2d|222" to Version.OmU,
            "imax|omu|2d|465" to Version.OmU,
            "omeu|2d|578" to Version.OmeU,
            "3d|465" to Version.DF,
            "screenx|ov|2d|706|465" to Version.OV,
            "2d|isens|ov|465" to Version.OV,
            "2d" to Version.DF,
            "" to Version.DF,
            "OV|2D" to Version.OV,
        )

        cases.forEach { (raw, expected) -> assertEquals(expected, UciVersionMarkers(raw).version, "data-version '$raw'") }
    }

    @Test
    fun `3D comes from the 3d token`() {
        assertTrue(UciVersionMarkers("3d|465").is3D)
        assertTrue(UciVersionMarkers("3d|isens|706|465").is3D)
        assertFalse(UciVersionMarkers("2d|465").is3D)
        assertFalse(UciVersionMarkers("imax|ov|2d").is3D)
    }

    @Test
    fun `conflicting language tokens give Unknown with the raw value`() {
        assertEquals(Version.Unknown("ov|omu|2d"), UciVersionMarkers("ov|omu|2d").version)
    }

    @Test
    fun `special events without a language token are Unknown, with one they keep it`() {
        assertEquals(Version.Unknown("2d|619|289"), UciVersionMarkers("2d|619|289").version)
        assertEquals(Version.Unknown("2d|619"), UciVersionMarkers("2d|619").version)
        assertEquals(Version.OmU, UciVersionMarkers("omu|2d|619|289").version)
        assertEquals(Version.OV, UciVersionMarkers("ov|2d|120|619|289").version)
        // Other attribute codes, e.g. 289 "UCI Events" at a children's event, keep the DF default.
        assertEquals(Version.DF, UciVersionMarkers("2d|289|638").version)
    }

    @Test
    fun `unknown tokens are tolerated and reported, numeric codes and formats are not`() {
        val markers = UciVersionMarkers("2d|dolby|ov|465|imax")

        assertEquals(Version.OV, markers.version)
        assertEquals(setOf("dolby"), markers.unknownTokens)
        assertEquals(emptySet(), UciVersionMarkers("screenx|isens|imax|3d|2d|706|465|675|674").unknownTokens)
    }
}
