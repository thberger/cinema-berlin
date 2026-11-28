package berlin.cinema.sources.uci

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** What a UCI program URL returned, read but not yet judged (that is [outcomeOn]'s job). */
internal sealed interface UciPage {

    /** Cloudflare's bot check ("Einen Moment bitte...") instead of the program. */
    data object BotChallenge : UciPage

    data class Program(
        /** `meta[property="uci:cinemaId"]`: the site the page is about, e.g. "82". */
        val siteId: String?,
        /** The first date filter (`#fp-datum-0`, labelled "Heute"): the Berlin date the page was rendered on. */
        val renderedOn: LocalDate?,
        /** Every performance on the page, deduplicated by [UciPerformance.sessionKey]. */
        val performances: List<UciPerformance>,
        /** Elements that had to be skipped, and unknown version tokens. */
        val warnings: List<String> = emptyList(),
    ) : UciPage
}

/** One film block of the list view. */
internal data class UciFilm(
    /** UCI's film ID from the title link, e.g. "413041". Not the block's `data-film-id`, which is a container ID. */
    val id: String?,
    val title: String,
    /** All genres in the site's order, so the primary genre comes first. */
    val genres: Set<String>,
    val pageUrl: String?,
)

/** One `a.badge-performance`: a single showing of [film]. */
internal data class UciPerformance(
    val film: UciFilm,
    /** Berlin wall-clock time. After-midnight shows carry their calendar date (00:01 on the 16th is the 16th). */
    val start: LocalDateTime,
    val markers: UciVersionMarkers,
    /** UCI's session key from the booking link, e.g. "1F602000023ZIQERCX". */
    val perfId: String?,
    val auditorium: String?,
) {
    /** Deduplication key: the perf_id, or what identifies a showing if a link ever lacks one. */
    val sessionKey: String
        get() = perfId ?: "${film.id ?: film.title}|$start|${auditorium.orEmpty()}"
}

/**
 * Reads the list view `/kinoprogramm/{slug}/{siteId}/list`. Pure: HTML in, [UciPage] out.
 *
 * Markup (see docs/research/uci.md §2 and §5):
 * ```
 * <div data-schedule-filter-item="536126">                       ← one block per film
 *   <h2 class="film-container__description__text__eventtitle">
 *     <a href="/film/{slug}/413041/berlin-east-side-gallery/82">Title</a>
 *   <ul class="film-info"><li>2. Spielwoche</li><li>159min</li><li>Action, Science-Fiction</li></ul>
 *   <a class="badge badge-performance" href="https://buchung…/?perf_id=…&amp;site_id=82"
 *      data-date="20261129" data-time="16:45" data-version="screenx|ov|2d|465" …>
 * ```
 */
internal object UciProgramParser {

    fun parse(html: String): UciPage {
        // The base URI lets `absUrl` turn the relative film links into absolute ones.
        val document = Jsoup.parse(html, UciSite.BASE_URL)
        if (document.isBotChallenge()) return UciPage.BotChallenge

        val warnings = mutableListOf<String>()
        val performances = document.select("div[data-schedule-filter-item]")
            .flatMap { block -> block.readPerformances(warn = warnings::add) }
            .distinctBy { it.sessionKey }

        val unknownTokens = performances.flatMapTo(sortedSetOf()) { it.markers.unknownTokens }
        if (unknownTokens.isNotEmpty()) {
            warnings += "unknown data-version tokens ${unknownTokens.joinToString()} (ignored for version and 3D)"
        }

        return UciPage.Program(
            siteId = document.selectFirst("""meta[property="uci:cinemaId"]""")?.attrOrNull("content"),
            renderedOn = document.getElementById("fp-datum-0")?.attrOrNull("value")?.let(::parseDateFilter),
            performances = performances,
            warnings = warnings,
        )
    }

    private fun Document.isBotChallenge(): Boolean =
        select("title").any { title -> CHALLENGE_TITLES.any { title.text().startsWith(it, ignoreCase = true) } }

    /** `warn` receives a message for every element that had to be skipped. */
    private fun Element.readPerformances(warn: (String) -> Unit): List<UciPerformance> {
        val badges = select("a.badge-performance")
        val film = readFilm()
        if (film == null) {
            warn("film block ${attr("data-schedule-filter-item")} without a title skipped (${badges.size} performances)")
            return emptyList()
        }
        val performances = badges.mapNotNull { it.readPerformance(film) }
        val skipped = badges.size - performances.size
        if (skipped > 0) warn("$skipped performances of '${film.title}' without a valid data-date/data-time skipped")
        return performances
    }

    private fun Element.readFilm(): UciFilm? {
        val link = selectFirst("h2.film-container__description__text__eventtitle a") ?: return null
        // jsoup's text() has already decoded entities like `&#039;` and collapsed the whitespace.
        val title = link.text().trim().takeIf { it.isNotEmpty() } ?: return null
        return UciFilm(
            id = FILM_ID_IN_PATH.find(link.attr("href"))?.groupValues?.get(1),
            title = title,
            genres = genres(),
            // Only links into UCI's own site; the page is untrusted input.
            pageUrl = link.absUrl("href").takeIf { it.startsWith(UciSite.BASE_URL) },
        )
    }

    /**
     * The genres item of `ul.film-info`. The list holds play week ("2. Spielwoche", or a "Neu" label),
     * runtime ("159min") and the comma-separated genres, but play week and runtime are missing for
     * many films. So the genres are whatever is left, not simply the third item.
     */
    private fun Element.genres(): Set<String> =
        select("ul.film-info > li")
            .filter { it.selectFirst(".event-label") == null }
            .map { it.text() }
            .filterNot { RUNTIME.matches(it) || PLAY_WEEK.matches(it) }
            .flatMap { it.split(',') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    private fun Element.readPerformance(film: UciFilm): UciPerformance? {
        val date = attrOrNull("data-date")?.let { LocalDate.Formats.ISO_BASIC.parseOrNull(it) } ?: return null
        val time = attrOrNull("data-time")?.let { LocalTime.Formats.ISO.parseOrNull(it) } ?: return null
        return UciPerformance(
            film = film,
            start = LocalDateTime(date, time),
            markers = UciVersionMarkers(attr("data-version")),
            // attr() returns the decoded href, so `&amp;site_id` is already `&site_id`.
            perfId = PERF_ID_IN_QUERY.find(attr("href"))?.groupValues?.get(1),
            auditorium = attrOrNull("data-tracking-auditorium"),
        )
    }

    /** The date filter's value looks like `= 20261128` (the last filter is `>= 20261205`, which fails here). */
    private fun parseDateFilter(value: String): LocalDate? =
        LocalDate.Formats.ISO_BASIC.parseOrNull(value.removePrefix("=").trim())

    private val CHALLENGE_TITLES = listOf("Einen Moment bitte", "Just a moment")
    private val FILM_ID_IN_PATH = Regex("""/film/[^/]+/(\d+)(?:/|$)""")
    private val PERF_ID_IN_QUERY = Regex("""[?&]perf_id=([A-Za-z0-9]+)""")
    private val RUNTIME = Regex("""\d+\s*min""")
    private val PLAY_WEEK = Regex("""\d+\.\s*Spielwoche""")
}

/** The attribute's trimmed value, or `null` if it is missing or blank (jsoup's `attr` returns "" for both). */
private fun Element.attrOrNull(key: String): String? = attr(key).trim().takeIf { it.isNotEmpty() }
