package berlin.cinema.sources.yorck

import berlin.cinema.domain.toBerlinDateTime
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlin.time.Instant

/** One showing as Yorck lists it: normalised, but not yet tied to one of our cinemas. */
internal data class YorckSession(
    /** Vista session key `<cinemaVistaId>-<sessionId>`, e.g. "1003-41541". Unique within a snapshot. */
    val id: String,
    /** The prefix of [id]. It is what `Cinema.externalId(SourceId.YORCK)` holds. */
    val cinemaVistaId: String,
    /** Start in Berlin wall-clock time (the source sends ISO-8601 with an offset). */
    val start: LocalDateTime,
    val film: YorckFilm,
    val format: YorckFormat,
)

/** The film a session belongs to. Sessions that only a special lists have no Vista film code and no film page. */
internal data class YorckFilm(
    val title: String,
    /** Vista film code, e.g. "HO00006070". */
    val filmId: String?,
    /** `<slug>` of `/filme/<slug>`, needed for the film detail request. */
    val filmSlug: String?,
    val bookingUrl: String?,
    /** The listing's `mainLabel`. Secondary genres need a detail request per film. */
    val mainGenres: Set<String>,
)

/** Everything we use from one `/filme` snapshot. */
internal data class YorckPage(
    /** Next.js build ID, needed for `/_next/data/<buildId>/…` URLs. Changes with every deploy. */
    val buildId: String?,
    val sessions: List<YorckSession>,
    /** Oddities found while reading the page: malformed entries, unknown format tags. */
    val warnings: List<String>,
)

internal sealed interface YorckPageParse {
    data class Parsed(val page: YorckPage) : YorckPageParse
    data class Invalid(val reason: String) : YorckPageParse
}

/**
 * Reads the program out of the `/filme` HTML.
 *
 * The showtimes aren't in the markup: they are rendered in the browser from the JSON that Next.js
 * embeds in `<script id="__NEXT_DATA__">`. Sessions are listed under `films[]` *and* `specials[]`;
 * neither list is complete on its own, and many sessions appear in both (or in two specials).
 */
internal object YorckPageParser {

    private val nextDataOpeningTag = Regex("""<script\b[^>]*\bid=["']__NEXT_DATA__["'][^>]*>""")

    fun parse(html: String): YorckPageParse {
        val script = nextDataScript(html) ?: return YorckPageParse.Invalid("no __NEXT_DATA__ script in the page")
        val nextData = try {
            yorckJson.decodeFromString<NextData>(script)
        } catch (e: SerializationException) {
            return YorckPageParse.Invalid("__NEXT_DATA__ is not readable JSON: ${e.message}")
        }
        val pageProps = nextData.props?.pageProps
        // The 404 page also has __NEXT_DATA__, just with empty pageProps.
        val films = pageProps?.films
            ?: return YorckPageParse.Invalid("__NEXT_DATA__ has no film list (page '${nextData.page}')")

        val collector = SessionCollector()
        films.forEach(collector::addFilm)
        pageProps.specials.forEach(collector::addSpecial)
        return YorckPageParse.Parsed(
            YorckPage(
                buildId = nextData.buildId?.takeIf(String::isUrlToken),
                sessions = collector.sessions(),
                warnings = collector.warnings(),
            ),
        )
    }

    /** The JSON inside the script tag. Next.js escapes `<` inside it, so the next `</script>` ends it. */
    private fun nextDataScript(html: String): String? {
        val openingTag = nextDataOpeningTag.find(html) ?: return null
        val jsonStart = openingTag.range.last + 1
        val jsonEnd = html.indexOf("</script>", startIndex = jsonStart)
        return if (jsonEnd < 0) null else html.substring(jsonStart, jsonEnd)
    }
}

/**
 * Collects sessions from films and specials. The first occurrence of a session ID wins, and films
 * are added before specials, so a film's context (Vista ID, slug, genre) beats a special's.
 */
private class SessionCollector {
    private val sessionsById = LinkedHashMap<String, YorckSession>()
    private val problems = mutableListOf<String>()

    /** Unknown format tag → first session that carried it, so each tag is reported once. */
    private val unknownTags = LinkedHashMap<String, String>()

    fun sessions(): List<YorckSession> = sessionsById.values.toList()

    fun warnings(): List<String> =
        problems + unknownTags.map { (tag, sessionId) -> "Unknown Yorck format tag '$tag' (first on session $sessionId), ignored" }

    fun addFilm(element: JsonElement) {
        val entry = element.decodeOrNull<FilmEntry> { problems += "Skipped a malformed film: $it" } ?: return
        val fields = entry.fields
        val title = fields.title?.cleanTitle()
        if (title == null) {
            problems += "Skipped film ${fields.vistaId ?: entry.sys?.id} without a title"
            return
        }
        val slug = fields.slug?.takeIf(String::isUrlToken)
        val film = YorckFilm(
            title = title,
            filmId = fields.vistaId ?: entry.sys?.id,
            filmSlug = slug,
            bookingUrl = slug?.let { "$YORCK_BASE_URL/filme/$it" },
            mainGenres = fields.mainLabel.strings().toSet(),
        )
        fields.sessions.forEach { add(it, film) }
    }

    fun addSpecial(element: JsonElement) {
        val entry = element.decodeOrNull<SpecialEntry> { problems += "Skipped a malformed special: $it" } ?: return
        val fields = entry.fields
        // A special is a series or event ("Creepy Crypt "); the film it assigns is what is actually shown.
        val title = fields.assignedFilms.assignedFilmTitle()?.cleanTitle() ?: fields.title?.cleanTitle()
        if (title == null) {
            problems += "Skipped special '${fields.slug}' without a title"
            return
        }
        val slug = fields.slug?.takeIf(String::isUrlToken)
        val film = YorckFilm(
            title = title,
            filmId = null,
            filmSlug = null,
            bookingUrl = slug?.let { "$YORCK_BASE_URL/specials/$it" },
            mainGenres = emptySet(),
        )
        fields.sessions.forEach { add(it, film) }
    }

    private fun add(element: JsonElement, film: YorckFilm) {
        val entry = element.decodeOrNull<SessionEntry> { problems += "Skipped a malformed session of '${film.title}': $it" }
            ?: return
        val id = entry.sys.id
        if (id in sessionsById) return

        val cinemaVistaId = id.substringBefore('-', missingDelimiterValue = "")
        val start = Instant.parseOrNull(entry.fields.startTime)?.toBerlinDateTime()
        if (cinemaVistaId.isEmpty() || start == null) {
            problems += "Skipped session '$id' of '${film.title}': unreadable ID or start time '${entry.fields.startTime}'"
            return
        }
        val format = YorckFormats.classify(entry.fields.formats)
        format.unknownTags.forEach { unknownTags.putIfAbsent(it, id) }
        sessionsById[id] = YorckSession(id, cinemaVistaId, start, film, format)
    }
}

/** `assignedFilms` is a single reference today; its plural name suggests it may become a list, so take the first. */
private fun JsonElement?.assignedFilmTitle(): String? {
    val firstFilm = if (this is JsonArray) firstOrNull() else this
    return firstFilm.at("fields", "title").strings().firstOrNull()
}

// DTOs mirroring the parts of __NEXT_DATA__ we read. Lists of entries stay JsonElement and are
// decoded one by one (see decodeOrNull), so one odd entry doesn't fail the whole page.

@Serializable
private class NextData(val buildId: String? = null, val page: String? = null, val props: Props? = null)

@Serializable
private class Props(val pageProps: ProgramPageProps? = null)

@Serializable
private class ProgramPageProps(val films: List<JsonElement>? = null, val specials: List<JsonElement> = emptyList())

@Serializable
private class Sys(val id: String)

@Serializable
private class FilmEntry(val sys: Sys? = null, val fields: FilmFields)

@Serializable
private class FilmFields(
    val title: String? = null,
    val vistaId: String? = null,
    val slug: String? = null,
    /** A string today; kept as JsonElement because the research notes saw it described as a list. */
    val mainLabel: JsonElement? = null,
    val sessions: List<JsonElement> = emptyList(),
)

@Serializable
private class SpecialEntry(val fields: SpecialFields)

@Serializable
private class SpecialFields(
    val title: String? = null,
    val slug: String? = null,
    val assignedFilms: JsonElement? = null,
    val sessions: List<JsonElement> = emptyList(),
)

@Serializable
private class SessionEntry(val sys: Sys, val fields: SessionFields)

@Serializable
private class SessionFields(val startTime: String, val formats: List<String> = emptyList())
