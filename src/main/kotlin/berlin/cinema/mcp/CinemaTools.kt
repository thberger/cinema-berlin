package berlin.cinema.mcp

import berlin.cinema.api.InvalidParameter
import berlin.cinema.api.ShowtimeParams
import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaCatalog
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.toBerlinDateTime
import berlin.cinema.service.Area
import berlin.cinema.service.FoundShowtime
import berlin.cinema.service.RefreshService
import berlin.cinema.service.SearchResult
import berlin.cinema.service.ShowtimeQuery
import berlin.cinema.service.ShowtimeSearch
import berlin.cinema.service.Snapshot
import berlin.cinema.service.SourceProblem
import berlin.cinema.service.SourceStatus
import berlin.cinema.service.nextPlannedRun
import io.ktor.http.Parameters
import io.ktor.http.parametersOf
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlin.time.Clock
import kotlin.time.Instant

/** What a tool answers: text for the model, and whether it is an error the model should react to. */
data class ToolAnswer(val text: String, val isError: Boolean = false)

/** A tool argument that can't be used. [argument] is the name the tool's schema uses. */
class InvalidArgument(val argument: String, message: String) : IllegalArgumentException(message)

/**
 * The four MCP tools as plain functions from JSON arguments to text, independent of the MCP SDK, so
 * they can be tested without a transport. [registerCinemaTools] wires them into an MCP server.
 *
 * The answers are compact text rather than JSON: one line per showing, then what was left out and
 * what isn't covered. That is what a language model reads best and what costs the fewest tokens.
 * `list_showtimes` and `where_is_film_playing` take the REST API's parameter names and go through
 * the same parser ([ShowtimeParams]), so the rules and the error messages are the same everywhere.
 */
class CinemaTools(
    private val refresh: RefreshService,
    private val search: ShowtimeSearch,
    private val catalog: CinemaCatalog,
    private val clock: Clock,
    private val plannedRefreshes: List<LocalTime>,
) {
    fun listShowtimes(arguments: JsonObject?): ToolAnswer = withSnapshot { snapshot ->
        val limit = arguments.limit()
        val now = clock.now()
        val query = ShowtimeParams.parse(arguments.toParameters(ShowtimeParams.ALL, extra = setOf(LIMIT)), catalog, now.berlinDate())
        val result = search.search(snapshot, query, now)
        ToolAnswer(Formats.showtimes(result, query, limit, refresh.isRefreshing))
    }

    fun whereIsFilmPlaying(arguments: JsonObject?): ToolAnswer = withSnapshot { snapshot ->
        val now = clock.now()
        val parameters = arguments.toParameters(WHERE_ARGUMENTS)
        if (parameters[ShowtimeParams.FILM].isNullOrBlank()) throw InvalidArgument(ShowtimeParams.FILM, "film is required: part of the film's title")
        // A film asked for by name is shown whatever its genre, and until the end of the day unless said otherwise.
        val query = ShowtimeParams.parse(parameters, catalog, now.berlinDate()).let { query ->
            query.copy(excludeGenres = emptySet(), until = query.until ?: END_OF_DAY)
        }
        ToolAnswer(Formats.whereIsFilmPlaying(search.search(snapshot, query, now), query))
    }

    fun listCinemas(arguments: JsonObject?): ToolAnswer = answering {
        val parameters = arguments.toParameters(setOf(ShowtimeParams.AREA))
        // The REST parser knows how to read an area; every other parameter stays at its default.
        val area = ShowtimeParams.parse(parameters, catalog, clock.now().berlinDate()).area
        ToolAnswer(Formats.cinemas(catalog.cinemas.filter { it in area }, area))
    }

    fun sourceStatus(): ToolAnswer = answering {
        val nextRun = nextPlannedRun(clock.now(), plannedRefreshes)
        ToolAnswer(Formats.sourceStatus(refresh.snapshot.value, refresh.isRefreshing, nextRun))
    }

    /** Runs [block] with the current snapshot, or answers with an error while there is none yet. */
    private fun withSnapshot(block: (Snapshot) -> ToolAnswer): ToolAnswer = answering {
        val snapshot = refresh.snapshot.value
            ?: return@answering ToolAnswer(
                if (refresh.isRefreshing) {
                    "No showtimes yet: the service has just started and its first refresh is still running, which takes a few minutes. Try again shortly."
                } else {
                    "No showtimes: no refresh has finished since the service started."
                },
                isError = true,
            )
        block(snapshot)
    }

    /** Bad arguments become an error answer that tells the model what would have worked. */
    private inline fun answering(block: () -> ToolAnswer): ToolAnswer = try {
        block()
    } catch (e: InvalidParameter) {
        ToolAnswer("Invalid argument '${e.parameter}': ${e.message}", isError = true)
    } catch (e: InvalidArgument) {
        ToolAnswer("Invalid argument '${e.argument}': ${e.message}", isError = true)
    }

    /**
     * The tool's JSON arguments as query parameters for [ShowtimeParams]: strings and numbers as
     * they are, arrays joined with commas, `excludeGenres: []` as "present but empty" (no genre filter).
     */
    private fun JsonObject?.toParameters(allowed: Set<String>, extra: Set<String> = emptySet()): Parameters {
        val arguments = this.orEmpty()
        val unknown = arguments.keys - allowed - extra
        if (unknown.isNotEmpty()) {
            throw InvalidArgument(unknown.sorted().first(), "Unknown argument ${unknown.sorted().joinToString()}. Known: ${(allowed + extra).joinToString()}")
        }
        val values = arguments.filterKeys { it in allowed }.mapNotNull { (name, value) ->
            when (value) {
                JsonNull -> null
                is JsonPrimitive -> name to listOf(value.content)
                is JsonArray -> name to listOf(value.joinToString(",") { (it as? JsonPrimitive)?.content.orEmpty() })
                is JsonObject -> throw InvalidArgument(name, "$name must be a string, a number or a list, not an object")
            }
        }.toMap()
        return parametersOf(values)
    }

    private fun JsonObject?.limit(): Int {
        val raw = this?.get(LIMIT) ?: return DEFAULT_LIMIT
        return (raw as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..MAX_LIMIT }
            ?: throw InvalidArgument(LIMIT, "limit must be a whole number from 1 to $MAX_LIMIT")
    }

    private fun Instant.berlinDate(): LocalDate = toBerlinDateTime().date

    companion object {
        const val LIMIT = "limit"
        const val DEFAULT_LIMIT = 100
        const val MAX_LIMIT = 500
        private val END_OF_DAY = LocalTime(23, 59)

        /** `where_is_film_playing` has no genre filter, so it doesn't take `excludeGenres`. */
        val WHERE_ARGUMENTS: Set<String> = ShowtimeParams.ALL - ShowtimeParams.EXCLUDE_GENRES
    }
}

/**
 * The text of the answers. Kept apart from [CinemaTools], which decides what to search, so the
 * wording can change without touching the logic. Times are Berlin wall-clock time throughout.
 */
internal object Formats {

    fun showtimes(result: SearchResult, query: ShowtimeQuery, limit: Int, refreshing: Boolean): String = buildString {
        appendLine("${windowText(result)} (Berlin time) · ${areaText(query.area)} · ${filterText(query)}")
        appendLine("Data fetched ${instantText(result.dataAsOf)}${if (refreshing) "; a refresh is running right now" else ""}.")
        appendLine()
        if (result.showtimes.isEmpty()) {
            appendLine("No showings in this window.")
        } else {
            appendLine("${result.showtimes.size} showings:")
            result.showtimes.take(limit).forEach { appendLine(showingLine(it, result.window.date)) }
            val more = result.showtimes.size - limit
            if (more > 0) appendLine("… and $more more. Narrow the time window, the area or the film to see them, or raise limit.")
        }
        appendNotes(result)
    }.trimEnd()

    fun whereIsFilmPlaying(result: SearchResult, query: ShowtimeQuery): String = buildString {
        val wanted = query.film.orEmpty()
        appendLine("Showings matching \"$wanted\", ${windowText(result)} (Berlin time) · ${areaText(query.area)}${versionsText(query)}")
        appendLine("Data fetched ${instantText(result.dataAsOf)}. The genre filter is off for this search.")
        appendLine()
        if (result.showtimes.isEmpty()) {
            appendLine("No showings of a film matching \"$wanted\" in this window. The title may be spelt differently, or it may play on another day.")
        }
        // Several films can match a loose title; group by film, then by cinema in order of their first showing.
        result.showtimes.groupBy { it.showtime.filmTitle }.forEach { (title, showings) ->
            appendLine("$title (${showingsText(showings.size)}):")
            showings.groupBy { it.cinema }.forEach { (cinema, atCinema) ->
                val times = atCinema.joinToString(", ") { "${timeText(it.showtime.start, result.window.date)} ${versionText(it)}" }
                val fallback = if (atCinema.any { it.isFallback }) " (via berlin.de)" else ""
                appendLine("  ${cinema.name} (${cinema.ortsteil}): $times$fallback")
            }
        }
        appendNotes(result)
    }.trimEnd()

    fun cinemas(cinemas: List<Cinema>, area: Area): String = buildString {
        appendLine("${cinemas.size} cinemas · ${areaText(area)}. The id, Bezirk or Ortsteil works as the area of a search.")
        cinemas.sortedWith(compareBy({ it.district }, { it.name.lowercase() })).groupBy { it.district }.forEach { (district, inDistrict) ->
            appendLine()
            appendLine("$district:")
            inDistrict.forEach { cinema ->
                val ring = if (cinema.insideRing) "inside the ring" else "outside the ring"
                appendLine("  ${cinema.name} [${cinema.id}], ${cinema.ortsteil}, $ring, showtimes from ${cinema.primarySource.displayName}")
            }
        }
    }.trimEnd()

    fun sourceStatus(snapshot: Snapshot?, refreshing: Boolean, nextRun: Instant): String = buildString {
        if (snapshot == null) {
            appendLine(if (refreshing) "The first refresh since the start is running; there is no data yet." else "No refresh has finished since the start.")
        } else {
            appendLine("Last refresh: ${instantText(snapshot.startedAt)} to ${instantText(snapshot.finishedAt)} (${snapshot.trigger.name.lowercase().replace('_', ' ')}), covering ${snapshot.days.keys.sorted().joinToString(" and ")}.")
            if (refreshing) appendLine("A refresh is running right now.")
        }
        appendLine("Next refresh: ${instantText(nextRun)}.")
        snapshot ?: return@buildString
        appendLine()
        SourceId.entries.mapNotNull { snapshot.sources[it] }.forEach { status ->
            appendLine(sourceLine(status))
            status.problems.take(MAX_PROBLEMS).forEach { appendLine("  - $it") }
            if (status.problems.size > MAX_PROBLEMS) appendLine("  - … ${status.problems.size - MAX_PROBLEMS} more")
        }
    }.trimEnd()

    // ------------------------------------------------------------------ pieces

    private fun StringBuilder.appendNotes(result: SearchResult) {
        if (result.excludedTitles.isNotEmpty()) {
            appendLine()
            appendLine("Left out by the genre filter: " + result.excludedTitles.joinToString("; ") {
                "${it.title}: ${it.reason.message} (${showingsText(it.showings)})"
            })
        }
        if (result.unclearTitles.isNotEmpty()) {
            appendLine()
            appendLine("Listed although the genre is unclear: " + result.unclearTitles.joinToString("; ") {
                "${it.title}: ${it.reasons.joinToString(", ") { reason -> reason.message }}"
            })
        }
        if (result.gaps.isNotEmpty()) {
            appendLine()
            appendLine("No current data, so these cinemas may be missing: " + result.gaps.joinToString("; ") { gap ->
                "${gap.cinema.name} on ${gap.date} (${gap.problems.joinToString(", ") { problemText(it) }})"
            })
        }
        if (result.kept.isNotEmpty()) {
            appendLine()
            appendLine("From an earlier load, because no source lists that day any more: " +
                result.kept.joinToString("; ") { "${it.cinema.name} on ${it.date} (loaded ${instantText(it.loadedAt)})" })
        }
        if (result.missingDates.isNotEmpty()) {
            appendLine()
            appendLine("The service holds only today and tomorrow, so nothing is known for ${result.missingDates.joinToString(", ")}.")
        }
    }

    private fun showingsText(count: Int) = if (count == 1) "1 showing" else "$count showings"

    private fun showingLine(found: FoundShowtime, queryDate: LocalDate): String {
        val marks = listOfNotNull(
            "via berlin.de".takeIf { found.isFallback },
            "earlier load".takeIf { found.keptFrom != null },
            "genre unclear".takeIf { found.genreDoubts.isNotEmpty() },
        )
        val suffix = if (marks.isEmpty()) "" else " (${marks.joinToString(", ")})"
        return "${timeText(found.showtime.start, queryDate)} ${found.showtime.filmTitle} ${versionText(found)} · ${found.cinema.name}, ${found.cinema.ortsteil}$suffix"
    }

    private fun versionText(found: FoundShowtime): String {
        val version = found.showtime.version.label.let { if (it == "?") "version unknown" else it }
        return if (found.showtime.is3D) "[$version, 3D]" else "[$version]"
    }

    /** "20:15", or "Mon 00:30" for a showing on another day than the one asked for. */
    private fun timeText(start: LocalDateTime, queryDate: LocalDate): String {
        val time = start.time.toString().take(5)
        return if (start.date == queryDate) time else "${weekday(start.date)} $time"
    }

    private fun windowText(result: SearchResult): String {
        val window = result.window
        val until = timeText(window.until, window.date)
        return "${weekday(window.date)} ${window.date}, ${window.from.time.toString().take(5)} to $until"
    }

    private fun areaText(area: Area): String = when (area) {
        Area.All -> "all of Berlin"
        Area.InsideRing -> "inside the S-Bahn ring"
        is Area.Districts -> area.names.sorted().joinToString(", ")
    }

    private fun filterText(query: ShowtimeQuery): String {
        val genres = if (query.excludeGenres.isEmpty()) "no genre filter" else "without ${query.excludeGenres.joinToString(", ")}"
        val film = query.film?.let { " · film \"$it\"" }.orEmpty()
        return genres + versionsText(query) + film
    }

    private fun versionsText(query: ShowtimeQuery): String =
        if (query.versions.isEmpty()) "" else " · versions ${query.versions.joinToString(", ") { it.label }}"

    private fun problemText(problem: SourceProblem): String {
        val kind = when (problem.kind) {
            SourceProblem.Kind.NOT_YET_PUBLISHED -> "not yet published"
            SourceProblem.Kind.STALE -> "stale"
            SourceProblem.Kind.UNREACHABLE -> "unreachable"
            SourceProblem.Kind.NOT_FETCHED -> "not fetched"
        }
        return "${problem.source.displayName} $kind"
    }

    private fun sourceLine(status: SourceStatus): String {
        val state = status.state.name.lowercase()
        val lastSuccess = status.lastSuccessAt?.let { "last success ${instantText(it)}" } ?: "no success since the start"
        val o = status.outcomes
        return "${status.source.displayName}: $state ($lastSuccess; cinema-days current ${o.current}, not yet published ${o.notYetPublished}, stale ${o.stale}, unreachable ${o.unreachable + o.unreachableDates})"
    }

    private fun instantText(instant: Instant): String {
        val local = instant.toBerlinDateTime()
        return "${weekday(local.date)} ${local.date} ${local.time.toString().take(5)}"
    }

    private fun weekday(date: LocalDate): String = date.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }

    private const val MAX_PROBLEMS = 10
}
