package berlin.cinema.sources.berlinde

import berlin.cinema.domain.Version
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateRange
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.format.char
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/** What one `kinodetail.php` page says, before it is checked against the requested dates. */
internal data class CinemaPage(
    /**
     * The days in berlin.de's database, from the search form's `#kino_datum` options: "Heute" up to the
     * end of the film week. Every berlin.de page has this form. Null if it is missing.
     */
    val publishedDays: LocalDateRange?,
    /** False if the page has no "Filme im …" block at all. */
    val hasProgramBlock: Boolean,
    /** Every showing on the page, deduplicated by film ID, start and version. */
    val screenings: List<Screening>,
    /** Oddities worth logging, e.g. an unknown version suffix. */
    val warnings: List<String>,
)

/** One showing on a cinema page. */
internal data class Screening(
    /** berlin.de's film ID from the `filmdetail.php/<id>` link, digits only. */
    val filmId: String,
    val title: FilmTitle,
    /** Berlin wall-clock time: the row's date plus the entry's time. */
    val start: LocalDateTime,
    val version: Version,
    /** The time's suffix as written, e.g. "DFmEnglU"; null for a time without suffix (German version). */
    val rawVersion: String?,
)

internal object CinemaPageParser {

    /** [today] resolves the two-digit years of the date cells. */
    fun parse(html: String, today: LocalDate): CinemaPage {
        val warnings = mutableListOf<String>()
        val document = Jsoup.parse(html)
        val programBlock = document.programBlock()
        val screenings = programBlock?.filmItems().orEmpty()
            .flatMap { it.filmScreenings(today, warn = warnings::add) }
            // A film has one row per version and day; should a row ever repeat, count it once.
            .distinctBy { Triple(it.filmId, it.start, it.version) }
        return CinemaPage(
            publishedDays = document.publishedDays(),
            hasProgramBlock = programBlock != null,
            screenings = screenings,
            warnings = warnings,
        )
    }
}

private val searchFormDate = LocalDate.Format { day(); char('.'); monthNumber(); char('.'); year() }

private val filmIdInLink = Regex("""filmdetail\.php/(\d+)""")

/** `option[value]` also matches the empty "<Alle Tage>" option; it doesn't parse as a date and drops out. */
private fun Document.publishedDays(): LocalDateRange? {
    val days = select("select#kino_datum option[value]").mapNotNull { searchFormDate.parseOrNull(it.attr("value")) }
    return if (days.isEmpty()) null else days.min()..days.max()
}

/**
 * The accordion headed "Filme im <cinema>". All program selectors are scoped to it, because the
 * transit section uses the same accordion markup and the page has teaser links to other films.
 */
private fun Document.programBlock(): Element? =
    select("div.modul-accordion").firstOrNull { block ->
        block.selectFirst("> h2.title")?.text()?.startsWith("Filme im") == true
    }

private fun Element.filmItems(): List<Element> = select("> ul.js-accordion > li")

/** All showings of one film entry (`li`): one table row per day and version, several times per row. */
private fun Element.filmScreenings(today: LocalDate, warn: (String) -> Unit): List<Screening> {
    val filmId = filmId()
    val titleText = selectFirst("span.js-accordion__trigger")?.text()
    if (filmId == null || titleText.isNullOrBlank()) {
        warn("film entry without film link or title skipped: '${text().take(80)}'")
        return emptyList()
    }
    val title = FilmTitle.parse(titleText)
    return select("table.table--compact > tbody > tr").flatMap { row -> row.rowScreenings(filmId, title, today, warn) }
}

/**
 * Chain cinemas have a ticket link (`a.trakkking`) before the film link, so pick the link by its
 * target instead of taking the first one. The digits-only pattern also means a film ID from the
 * page can never turn into anything but a berlin.de film page URL.
 */
private fun Element.filmId(): String? =
    select("div.js-accordion__panel a[href*=filmdetail.php/]")
        .firstNotNullOfOrNull { link -> filmIdInLink.find(link.attr("href"))?.groupValues?.get(1) }

/** One table row (`tr`): a date cell (`Sa, 28.11.26`) and a times cell (`12:30 (OmU), 20:00 (OmU)`). */
private fun Element.rowScreenings(filmId: String, title: FilmTitle, today: LocalDate, warn: (String) -> Unit): List<Screening> {
    val cells = select("> td")
    if (cells.size < 2) return emptyList()
    val dateText = cells[0].text()
    val rowDate = RowDate.parse(dateText, today)
    if (rowDate == null) {
        warn("unreadable date '$dateText' for film $filmId")
        return emptyList()
    }
    if (!rowDate.weekdayMatches) warn("weekday in '$dateText' doesn't match ${rowDate.date} (film $filmId)")

    val entries = TimeEntry.parseCell(cells[1].text()) { warn("unreadable time '$it' on ${rowDate.date} for film $filmId") }
    return entries.map { entry ->
        val start = LocalDateTime(rowDate.date, entry.time)
        Screening(filmId, title, start, version = versionOf(entry.suffix, start, filmId, warn), rawVersion = entry.suffix)
    }
}

/** No suffix means the German version (docs/sources.md §5); an unknown suffix is kept raw. */
private fun versionOf(suffix: String?, start: LocalDateTime, filmId: String, warn: (String) -> Unit): Version {
    if (suffix == null) return Version.DF
    return Version.fromCommonToken(suffix) ?: Version.Unknown(suffix).also {
        warn("unknown version suffix '($suffix)' at $start for film $filmId")
    }
}
