package berlin.cinema.config

import berlin.cinema.domain.Chain
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.SourceId
import berlin.cinema.testsupport.testCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class CinemaCatalogLoaderTest {

    @Test
    fun `cinemas yaml loads all 48 cinemas`() {
        assertEquals(48, testCatalog.cinemas.size)
        assertEquals(41, testCatalog.cinemas.count { it.insideRing })
    }

    @Test
    fun `every cinema has a berlin de ID and chain cinemas have their chain ID`() {
        testCatalog.cinemas.forEach { assertNotNull(it.externalId(SourceId.BERLIN_DE), "berlin.de ID of ${it.id}") }

        val counts = SourceId.entries.associateWith { testCatalog.listedBy(it).size }
        assertEquals(mapOf(SourceId.YORCK to 14, SourceId.CINESTAR to 2, SourceId.UCI to 1, SourceId.CINEMAXX to 1, SourceId.BERLIN_DE to 48), counts)
    }

    @Test
    fun `external IDs resolve to our cinema and decide the primary source`() {
        val kant = assertNotNull(testCatalog.byExternalId(SourceId.YORCK, "1019"))

        assertEquals(CinemaId("kant-kino"), kant.id)
        assertEquals(kant, testCatalog.byExternalId(SourceId.BERLIN_DE, "30208"))
        assertEquals(SourceId.YORCK, kant.primarySource)
        assertEquals(SourceId.BERLIN_DE, testCatalog[CinemaId("fsk")]?.primarySource)
        // Cineplex is a chain without an adapter, so berlin.de stays primary.
        assertEquals(Chain.CINEPLEX, testCatalog[CinemaId("cineplex-neukoelln-arcaden")]?.chain)
        assertEquals(SourceId.BERLIN_DE, testCatalog[CinemaId("cineplex-neukoelln-arcaden")]?.primarySource)
    }

    @Test
    fun `duplicate IDs are rejected`() {
        val entry = """
            - id: a
              name: A
              berlinDeName: A
              address: x
              district: Mitte
              ortsteil: Mitte
              insideRing: true
              chain: independent
              berlinDeId: "1"
        """.trimIndent().prependIndent("  ")

        assertFailsWith<IllegalArgumentException> { CinemaCatalogLoader.parse("cinemas:\n$entry\n$entry") }
    }
}
