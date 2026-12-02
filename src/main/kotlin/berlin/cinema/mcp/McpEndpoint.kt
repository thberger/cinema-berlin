package berlin.cinema.mcp

import berlin.cinema.api.ShowtimeParams
import berlin.cinema.domain.CinemaCatalog
import berlin.cinema.domain.VersionKind
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.modelcontextprotocol.kotlin.sdk.server.DnsRebindingProtection
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.StreamableHttpServerTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.URI

/**
 * The remote MCP server at `/mcp`, over Streamable HTTP, stateless.
 *
 * Stateless means every POST gets a fresh transport and server session, which is closed again when
 * the answer is sent. Nothing is kept between requests, so a restart or a second instance can't
 * break a client's session, and there is no GET stream (GET and DELETE answer 405). It fits tools
 * that only read: each call is answered from the current snapshot.
 *
 * The transport is mounted by hand on a route instead of with the SDK's `mcpStatelessStreamableHttp`,
 * because that helper installs its own routing and couldn't sit inside `authenticate {}` (Phase 8).
 *
 * @param publicBaseUrl the service's public URL; its host is allowed next to localhost. DNS-rebinding
 *   protection rejects any other `Host` header, so a web page can't reach a local copy through a
 *   rebound domain.
 */
/** The SDK's own localhost defaults, which it keeps `internal`. */
private val localHosts = listOf("localhost", "127.0.0.1", "[::1]")
private val localOrigins = listOf("http://localhost", "http://127.0.0.1", "http://[::1]")

fun Route.mcpEndpoint(tools: CinemaTools, catalog: CinemaCatalog, publicBaseUrl: String) {
    val publicHost = URI(publicBaseUrl).host
    route("/mcp") {
        // The SDK's own JSON settings, for this subtree only (see installAppJson for /api).
        install(ContentNegotiation) { json(McpJson) }
        install(DnsRebindingProtection) {
            allowedHosts = (localHosts + publicHost).distinct()
            allowedOrigins = (localOrigins + publicBaseUrl).distinct()
        }
        post {
            val transport = StreamableHttpServerTransport(StreamableHttpServerTransport.Configuration(enableJsonResponse = true))
            transport.setSessionIdGenerator(null) // no session ID: stateless
            val session = cinemaMcpServer(tools, catalog).createSession(transport)
            try {
                transport.handleRequest(null, call)
            } finally {
                session.close()
            }
        }
        get { onlyPost() }
        delete { onlyPost() }
    }
}

private suspend fun RoutingContext.onlyPost() {
    call.response.header(HttpHeaders.Allow, "POST")
    call.respond(HttpStatusCode.MethodNotAllowed)
}

/** What a client shows the model about the server as a whole, before any tool is called. */
private const val INSTRUCTIONS = """Showtimes of 48 Berlin cinemas (Yorck, CineStar, UCI, CinemaxX and independent cinemas via berlin.de) for today and tomorrow, loaded several times a day; source_status says when.
All times are Berlin wall-clock time. Showings that have already started never appear.
Language versions: DF = German, OmU = original with German subtitles, OmeU = original with English subtitles, OV = original without subtitles, DFmeU = German with English subtitles.
list_showtimes leaves out horror unless asked otherwise; where_is_film_playing never filters by genre.
Answers say which cinemas had no current data and which films were left out or have an unclear genre. Tell the user when that matters instead of presenting a list as complete."""

/** A new server per request, as the stateless transport expects; building one only registers four tools. */
internal fun cinemaMcpServer(tools: CinemaTools, catalog: CinemaCatalog): Server = Server(
    Implementation(name = "cinema-berlin", version = "0.1.0", title = "Kino Berlin"),
    ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
    instructions = INSTRUCTIONS,
).apply { registerCinemaTools(tools, catalog) }

/** Read-only tools over our own snapshot: they change nothing and don't reach out to other sites when called. */
private val readOnly = ToolAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false)

private fun ToolAnswer.toResult() = CallToolResult(content = listOf(TextContent(text)), isError = isError)

internal fun Server.registerCinemaTools(tools: CinemaTools, catalog: CinemaCatalog) {
    val districts = catalog.cinemas.map { it.district }.distinct().sorted()
    val ortsteile = catalog.cinemas.map { it.ortsteil }.distinct().sorted()
    val areaDescription = "Where: \"inside_ring\" (inside the S-Bahn ring), \"all\" (default), or one or more districts " +
        "separated by commas, e.g. \"Kreuzberg,Neukölln\". Bezirke: ${districts.joinToString()}. Ortsteile: ${ortsteile.joinToString()}."

    addTool(
        name = "list_showtimes",
        title = "List showtimes",
        description = "List film showings at Berlin cinemas that start in a time window, in order of start time, with the " +
            "language version. Defaults: today, starting at least 15 minutes from now, for the next two hours, all of Berlin, " +
            "horror left out. Use it for questions like \"what's on tonight inside the ring after 20:00 in the original version?\". " +
            "The answer also lists films left out by the genre filter, films whose genre is unclear, and cinemas without current data.",
        inputSchema = ToolSchema(
            properties = buildJsonObject {
                commonQueryProperties(areaDescription)
                putJsonObject(ShowtimeParams.EXCLUDE_GENRES) {
                    put("type", "array")
                    putJsonObject("items") { put("type", "string") }
                    put("description", "Genres to leave out, matched as part of a genre name (\"horror\" also catches \"Horrorfilm\"). Default [\"horror\"]; [] turns the genre filter off.")
                }
                putJsonObject(CinemaTools.LIMIT) {
                    put("type", "integer")
                    put("minimum", 1)
                    put("maximum", CinemaTools.MAX_LIMIT)
                    put("description", "Most showings to list (default ${CinemaTools.DEFAULT_LIMIT}); the answer says how many more there are.")
                }
            },
            required = emptyList(),
        ),
        toolAnnotations = readOnly,
    ) { request -> tools.listShowtimes(request.arguments).toResult() }

    addTool(
        name = "where_is_film_playing",
        title = "Where is a film playing",
        description = "Find where and when a particular film is playing, e.g. \"Where is Hamnet playing today from 8 pm?\". " +
            "The title matches loosely: part of it is enough, small typos are fine. The genre filter is off, so the film is found " +
            "whatever its genre. Defaults: today, starting at least 15 minutes from now, until the end of the day, all of Berlin. " +
            "Answers per film and cinema with times and versions.",
        inputSchema = ToolSchema(
            properties = buildJsonObject { commonQueryProperties(areaDescription, untilDefault = "the end of the day (23:59)") },
            required = listOf(ShowtimeParams.FILM),
        ),
        toolAnnotations = readOnly,
    ) { request -> tools.whereIsFilmPlaying(request.arguments).toResult() }

    addTool(
        name = "list_cinemas",
        title = "List cinemas",
        description = "List the Berlin cinemas the service covers, by Bezirk, with Ortsteil, whether they are inside the S-Bahn " +
            "ring, and which site their showtimes come from. Use it to answer which cinemas are covered or near a place, " +
            "or to find valid names for the area of a search.",
        inputSchema = ToolSchema(
            properties = buildJsonObject {
                putJsonObject(ShowtimeParams.AREA) {
                    put("type", "string")
                    put("description", areaDescription)
                }
            },
            required = emptyList(),
        ),
        toolAnnotations = readOnly,
    ) { request -> tools.listCinemas(request.arguments).toResult() }

    addTool(
        name = "source_status",
        title = "Source status",
        description = "Show how current the data is: when the last refresh ran, when the next one is due, and for each source " +
            "(Yorck, CineStar, UCI, CinemaxX, berlin.de) whether its data is current, partly stale or unreachable, with the problems found.",
        inputSchema = ToolSchema(properties = buildJsonObject { }, required = emptyList()),
        toolAnnotations = readOnly,
    ) { tools.sourceStatus().toResult() }
}

/** The properties both search tools share; the names are those of `GET /api/showtimes`. */
private fun JsonObjectBuilder.commonQueryProperties(areaDescription: String, untilDefault: String = "two hours after from") {
    putJsonObject(ShowtimeParams.FILM) {
        put("type", "string")
        put("description", "Part of the film title; small typos are fine.")
    }
    putJsonObject(ShowtimeParams.DATE) {
        put("type", "string")
        put("description", "\"today\" (default), \"tomorrow\" or a date like 2026-11-29. Only today and tomorrow have data.")
    }
    putJsonObject(ShowtimeParams.FROM) {
        put("type", "string")
        put("pattern", "^\\d{2}:\\d{2}$")
        put("description", "Earliest start as HH:MM. Default: now for today, 00:00 for tomorrow.")
    }
    putJsonObject(ShowtimeParams.UNTIL) {
        put("type", "string")
        put("pattern", "^\\d{2}:\\d{2}$")
        put("description", "Latest start as HH:MM, inclusive. Default: $untilDefault. A time before 06:00 that is earlier than from means the night after, e.g. from 20:00 until 01:00.")
    }
    putJsonObject(ShowtimeParams.LEAD) {
        put("type", "integer")
        put("minimum", 0)
        put("maximum", ShowtimeParams.MAX_LEAD_MINUTES)
        put("description", "Minutes from now a showing must start at the earliest, e.g. the time to get there. Default 15.")
    }
    putJsonObject(ShowtimeParams.AREA) {
        put("type", "string")
        put("description", areaDescription)
    }
    putJsonObject(ShowtimeParams.VERSIONS) {
        put("type", "array")
        putJsonObject("items") {
            put("type", "string")
            putJsonArray("enum") { VersionKind.entries.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.label)) } }
        }
        put("description", "Language versions to show; all if left out. For \"original version\" use [\"OmU\", \"OmeU\", \"OV\"].")
    }
}
