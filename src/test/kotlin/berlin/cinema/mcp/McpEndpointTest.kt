package berlin.cinema.mcp

import berlin.cinema.config.AppConfig
import berlin.cinema.domain.Version
import berlin.cinema.module
import berlin.cinema.service.RefreshService
import berlin.cinema.service.RefreshTrigger
import berlin.cinema.testsupport.FixedClock
import berlin.cinema.testsupport.programSources
import berlin.cinema.testsupport.showtime
import berlin.cinema.testsupport.testCatalog
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/** Talks to `/mcp` with the SDK's own client, the way Claude does: initialize, list the tools, call them. */
class McpEndpointTest {

    // The endpoint itself, without authentication; McpAuthTest covers the OAuth layer.
    private val config = AppConfig.fromEnv(mapOf("REFRESH_ON_STARTUP" to "false", "MCP_AUTH" to "none"))

    /** Saturday 2026-11-28, 19:00 in Berlin. */
    private val clock = FixedClock(Instant.parse("2026-11-28T18:00:00Z"))

    private val program = listOf(
        showtime("kant-kino", "Wicked: Teil 2", "2026-11-28T19:30", genres = setOf("Musical")),
        showtime("fsk", "Sentimental Value", "2026-11-28T20:00", Version.OmU, setOf("Drama")),
        showtime("kant-kino", "Bring Her Back", "2026-11-28T20:15", Version.OV, setOf("Horror")),
        showtime("yorck", "Sneak Preview", "2026-11-28T20:45", Version.Unknown("Sneak")),
        showtime("fsk", "Bring Her Back", "2026-11-28T22:00", Version.OmU, setOf("Thriller")),
    )

    /** Starts the app, optionally refreshes, and connects an MCP client to it. */
    private fun withMcp(refreshFirst: Boolean = true, block: suspend ApplicationTestBuilder.(Client) -> Unit) = testApplication {
        lateinit var service: RefreshService
        application { service = module(config, testCatalog, programSources(program), clock) }
        startApplication()
        if (refreshFirst) service.refresh(RefreshTrigger.STARTUP)

        val mcp = Client(Implementation(name = "test-client", version = "1.0"))
        mcp.connect(StreamableHttpClientTransport(localClient(), "/mcp"))
        try {
            block(mcp)
        } finally {
            mcp.close()
        }
    }

    /**
     * Ktor's test client sends no Host header, which every real HTTP/1.1 client does. The MCP route
     * rejects requests without one (DNS-rebinding protection), so the tests add it.
     */
    private fun ApplicationTestBuilder.localClient() = createClient {
        defaultRequest { header(HttpHeaders.Host, "localhost") }
    }

    private val CallToolResult.text: String get() = content.filterIsInstance<TextContent>().joinToString("\n") { it.text }

    @Test
    fun `the four tools are listed, read-only, with the REST parameter names`() = withMcp { mcp ->
        val tools = mcp.listTools().tools.associateBy { it.name }

        assertEquals(setOf("list_showtimes", "where_is_film_playing", "list_cinemas", "source_status"), tools.keys)
        assertTrue(tools.values.all { it.annotations?.readOnlyHint == true })
        val showtimeArguments = tools.getValue("list_showtimes").inputSchema.properties?.jsonObject?.keys.orEmpty()
        assertEquals(setOf("date", "from", "until", "lead", "area", "film", "versions", "excludeGenres", "limit"), showtimeArguments)
        assertEquals(listOf("film"), tools.getValue("where_is_film_playing").inputSchema.required)
    }

    @Test
    fun `the server explains itself to the model`() = withMcp { mcp ->
        assertTrue("Berlin wall-clock time" in mcp.serverInstructions.orEmpty())
    }

    @Test
    fun `list_showtimes answers the typical question as compact text`() = withMcp { mcp ->
        val result = mcp.callTool("list_showtimes", mapOf("area" to "inside_ring", "until" to "22:30"))

        assertEquals(false, result.isError ?: false)
        val text = result.text
        assertTrue(text.startsWith("Sat 2026-11-28, 19:15 to 22:30 (Berlin time) · inside the S-Bahn ring · without horror"), text)
        assertTrue("19:30 Wicked: Teil 2 [DF] · Kant Kino, Charlottenburg\n" in text, text)
        assertTrue("20:45 Sneak Preview [version unknown] · Yorck, Kreuzberg (genre unclear)" in text, text)
        assertTrue("Left out by the genre filter: Bring Her Back: genre 'Horror' from Yorck (2 showings)" in text, text)
        assertTrue("Listed although the genre is unclear: Sneak Preview: no source gives a genre" in text, text)
    }

    @Test
    fun `where_is_film_playing finds a film whatever its genre, by cinema`() = withMcp { mcp ->
        // "brign": two letters swapped, one typo in a five-letter word.
        val text = mcp.callTool("where_is_film_playing", mapOf("film" to "brign her back")).text

        assertTrue(text.startsWith("Showings matching \"brign her back\", Sat 2026-11-28, 19:15 to 23:59"), text)
        assertTrue("Bring Her Back (2 showings):\n  Kant Kino (Charlottenburg): 20:15 [OV]\n  fsk (Kreuzberg): 22:00 [OmU]" in text, text)
        assertTrue("genre filter is off" in text)
    }

    @Test
    fun `bad arguments come back as errors that say what would have worked`() = withMcp { mcp ->
        val badArea = mcp.callTool("list_showtimes", mapOf("area" to "Kreutzberg"))
        assertEquals(true, badArea.isError)
        assertTrue(badArea.text.startsWith("Invalid argument 'area': Unknown district Kreutzberg. Known: "), badArea.text)

        val noFilm = mcp.callTool("where_is_film_playing", emptyMap())
        assertEquals("Invalid argument 'film': film is required: part of the film's title", noFilm.text)

        val unknown = mcp.callTool("list_showtimes", mapOf("radius" to 2))
        assertTrue(unknown.text.startsWith("Invalid argument 'radius': Unknown argument radius."), unknown.text)
    }

    @Test
    fun `list_cinemas and source_status`() = withMcp { mcp ->
        val kreuzberg = mcp.callTool("list_cinemas", mapOf("area" to "Kreuzberg")).text
        assertTrue(kreuzberg.startsWith("5 cinemas · Kreuzberg."), kreuzberg)
        assertTrue("  fsk [fsk], Kreuzberg, inside the ring, showtimes from berlin.de" in kreuzberg, kreuzberg)

        val status = mcp.callTool("source_status", emptyMap()).text
        assertTrue("Next daily refresh: Sun 2026-11-29 14:00." in status, status)
        assertTrue("\nYorck: current (last success " in status, status)
    }

    @Test
    fun `before the first refresh the tools say so instead of answering empty`() = withMcp(refreshFirst = false) { mcp ->
        val result = mcp.callTool("list_showtimes", emptyMap())

        assertEquals(true, result.isError)
        assertTrue(result.text.startsWith("No showtimes"), result.text)
    }

    @Test
    fun `only POST is served, and only to known hosts`() = testApplication {
        application { module(config, testCatalog, programSources(program), clock) }

        val get = localClient().get("/mcp")
        assertEquals(HttpStatusCode.MethodNotAllowed, get.status)
        assertEquals("POST", get.headers[HttpHeaders.Allow])

        // A page on another domain that rebinds its name to this machine sends its own Host header.
        val rebound = client.post("/mcp") {
            header(HttpHeaders.Host, "evil.example")
            contentType(ContentType.Application.Json)
            setBody("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
        }
        assertEquals(HttpStatusCode.Forbidden, rebound.status)
    }
}
