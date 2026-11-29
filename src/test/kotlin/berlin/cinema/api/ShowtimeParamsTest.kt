package berlin.cinema.api

import berlin.cinema.domain.VersionKind
import berlin.cinema.service.Area
import berlin.cinema.service.ShowtimeQuery
import berlin.cinema.testsupport.testCatalog
import io.ktor.http.Parameters
import io.ktor.http.parametersOf
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration

class ShowtimeParamsTest {

    private val today = LocalDate(2026, 11, 28)

    private fun parse(vararg pairs: Pair<String, String>): ShowtimeQuery {
        // groupBy turns repeated names into one entry with several values, as a query string would.
        val parameters = parametersOf(pairs.groupBy({ it.first }, { it.second }))
        return ShowtimeParams.parse(parameters, testCatalog, today)
    }

    private fun failing(vararg pairs: Pair<String, String>): InvalidParameter =
        assertFailsWith<InvalidParameter> { parse(*pairs) }

    @Test
    fun `no parameters is the default query`() {
        assertEquals(ShowtimeQuery(), ShowtimeParams.parse(Parameters.Empty, testCatalog, today))
    }

    @Test
    fun `every parameter is read, lists comma-separated or repeated`() {
        val query = parse(
            "date" to "tomorrow",
            "from" to "20:00",
            "until" to "01:00",
            "lead" to "0",
            "area" to "Kreuzberg,neukoelln",
            "film" to "  panem ",
            "versions" to "OmU",
            "versions" to "ov",
            "excludeGenres" to "horror,kinderfilm",
        )

        assertEquals(
            ShowtimeQuery(
                date = LocalDate(2026, 11, 29),
                from = LocalTime(20, 0),
                until = LocalTime(1, 0),
                minLead = Duration.ZERO,
                area = Area.Districts(setOf("Kreuzberg", "Neukölln")),
                film = "panem",
                versions = setOf(VersionKind.OMU, VersionKind.OV),
                excludeGenres = setOf("horror", "kinderfilm"),
            ),
            query,
        )
    }

    @Test
    fun `area keywords, blank values and switching the genre filter off`() {
        assertEquals(Area.InsideRing, parse("area" to "inside_ring").area)
        assertEquals(Area.All, parse("area" to "ALL").area)
        assertEquals(ShowtimeQuery(), parse("from" to "", "film" to " ", "versions" to ","))
        assertEquals(emptySet(), parse("excludeGenres" to "").excludeGenres)
        assertEquals(emptySet(), parse("excludeGenres" to "none").excludeGenres)
        assertEquals(LocalDate(2026, 12, 24), parse("date" to "2026-12-24").date)
    }

    @Test
    fun `unusable values name the parameter`() {
        // A list of pairs, not a map: "from" appears twice.
        val cases = listOf(
            "date" to listOf("date" to "29.11.2026"),
            "from" to listOf("from" to "8pm"),
            "until" to listOf("until" to "24:00"),
            "lead" to listOf("lead" to "-5"),
            "area" to listOf("area" to "inside_ring,Kreuzberg"),
            "versions" to listOf("versions" to "OmU,Original"),
            "excludeGenres" to listOf("excludeGenres" to "none,horror"),
            "film" to listOf("film" to "x".repeat(101)),
            "from" to listOf("from" to "19:00", "from" to "20:00"),
        )
        cases.forEach { (parameter, pairs) ->
            assertEquals(parameter, failing(*pairs.toTypedArray()).parameter, "for $pairs")
        }
    }

    @Test
    fun `the messages say what would have worked`() {
        assertEquals("Unknown parameter versoins. Known: ${ShowtimeParams.ALL.joinToString()}", failing("versoins" to "OmU").message)
        assertEquals("Unknown version 'Original'. Known: DF, OmU, OmeU, OV, DFmeU, Dub, Unknown", failing("versions" to "Original").message)
        assertTrue("Known: " in failing("area" to "Kreutzberg").message.orEmpty())
    }
}
