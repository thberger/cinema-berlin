package berlin.cinema.mcp

import berlin.cinema.domain.Version
import berlin.cinema.service.GenreRules
import berlin.cinema.service.RefreshService
import berlin.cinema.service.RefreshTrigger
import berlin.cinema.service.Refresher
import berlin.cinema.service.ShowtimeSearch
import berlin.cinema.testsupport.FixedClock
import berlin.cinema.testsupport.programSources
import berlin.cinema.testsupport.showtime
import berlin.cinema.testsupport.testCatalog
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The tools as plain functions, without a transport: argument mapping and the text's edge cases. */
class CinemaToolsTest {

    /** Saturday 2026-11-28, 19:00 in Berlin. */
    private val clock = FixedClock(Instant.parse("2026-11-28T18:00:00Z"))

    private val program = listOf(
        showtime("kant-kino", "Bring Her Back", "2026-11-28T20:15", Version.OV, setOf("Horror")),
        showtime("fsk", "Sentimental Value", "2026-11-28T20:00", Version.OmU, setOf("Drama")),
        showtime("fsk", "Sentimental Value", "2026-11-28T20:30", Version.DF, setOf("Drama")),
        showtime("fsk", "Sentimental Value", "2026-11-28T20:50", Version.OmeU, setOf("Drama")),
        showtime("kant-kino", "Late Show", "2026-11-29T00:30", genres = setOf("Komödie")),
    )

    private suspend fun TestScope.tools(): CinemaTools {
        val refresh = RefreshService(Refresher(programSources(program), testCatalog)::fetch, testCatalog, clock, backgroundScope)
        refresh.refresh(RefreshTrigger.STARTUP)
        return CinemaTools(refresh, ShowtimeSearch(testCatalog, GenreRules.NONE, clock), testCatalog, clock, LocalTime(14, 0))
    }

    private fun arguments(build: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(build)

    @Test
    fun `lists may come as JSON arrays, and an empty excludeGenres turns the filter off`() = runTest {
        val tools = tools()

        val original = tools.listShowtimes(arguments { putJsonArray("versions") { add(JsonPrimitive("OmU")); add(JsonPrimitive("OV")) } }).text
        assertTrue("20:00 Sentimental Value [OmU]" in original, original)
        assertFalse("[DF]" in original, original)

        val withHorror = tools.listShowtimes(arguments { put("excludeGenres", JsonArray(emptyList())) }).text
        assertTrue("20:15 Bring Her Back [OV]" in withHorror, withHorror)
        assertTrue("no genre filter" in withHorror, withHorror)
    }

    @Test
    fun `a long answer stops at the limit and says how many are left`() = runTest {
        val answer = tools().listShowtimes(arguments { put("limit", 2); put("excludeGenres", JsonArray(emptyList())) }).text

        assertTrue("4 showings:\n20:00 Sentimental Value [OmU]" in answer, answer)
        assertTrue("… and 2 more. Narrow the time window" in answer, answer)
    }

    @Test
    fun `a showing after midnight carries its day`() = runTest {
        val answer = tools().listShowtimes(arguments { put("from", "22:00"); put("until", "01:00") }).text

        assertTrue("Sat 2026-11-28, 22:00 to Sun 01:00" in answer, answer)
        assertTrue("Sun 00:30 Late Show [DF] · Kant Kino, Charlottenburg" in answer, answer)
    }

    @Test
    fun `a limit out of range is an error`() = runTest {
        val answer = tools().listShowtimes(arguments { put("limit", 0) })

        assertTrue(answer.isError)
        assertEquals("Invalid argument 'limit': limit must be a whole number from 1 to 500", answer.text)
    }
}
