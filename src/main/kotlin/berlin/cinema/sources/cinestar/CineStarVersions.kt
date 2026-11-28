package berlin.cinema.sources.cinestar

import berlin.cinema.domain.Version
import org.jsoup.parser.Parser

/*
 * Language version and display title for CineStar showtimes (docs/research/cinestar.md §5).
 *
 * Both the showtime attributes and the markers in the showtime `name` make "claims" about the version.
 * If all claims agree on exactly one version, that's it; no claim or contradicting claims give Unknown.
 */

private const val AUDIO_PREFIX = "AUDIO_"
private const val LANG_PREFIX = "LANG_"

private val versionFlags = setOf("OV", "OMU", "SUBS")

/** LANG codes that never indicate a dub: German, English (the usual original) and "Allgemein". */
private val nonDubLanguages = setOf("DE", "EN", "ALL")

/**
 * `LANG_xx` code → language name, as the site's own attribute table (`/api/attribute/`) labels them.
 * Note the site's quirk: `LANG_HI` is Telugu and `LANG_IN` is Hindi. Unknown codes are used as they are.
 */
private val languageNames = mapOf(
    "UK" to "Ukrainisch",
    "ES" to "Spanisch",
    "FR" to "Französisch",
    "IT" to "Italienisch",
    "JA" to "Japanisch",
    "KO" to "Koreanisch",
    "PL" to "Polnisch",
    "RU" to "Russisch",
    "TR" to "Türkisch",
    "IN" to "Hindi",
    "HI" to "Telugu",
)

/** Language abbreviations in showtime names, as in "Wie verhext (ukr.)". */
private val nameLanguages = mapOf("ukr." to "Ukrainisch")

private val parenthesized = Regex("""\(([^()]*)\)""")
private val trailingParenthesized = Regex("""\s*\(([^()]*)\)\s*$""")

/** The attribute codes that concern the language (AUDIO_*, LANG_*, OV, OMU, SUBS), joined for [berlin.cinema.domain.Showtime.rawVersion]. */
internal fun List<String>.rawVersion(): String? =
    filter { it.startsWith(AUDIO_PREFIX) || it.startsWith(LANG_PREFIX) || it in versionFlags }
        .joinToString(",")
        .takeIf { it.isNotEmpty() }

/**
 * The version of one showtime from its attribute [codes] and its [name] ("Wie verhext (ukr.)").
 *
 * Attribute rules:
 * 1. `AUDIO_OV`/`AUDIO_OmU`/`AUDIO_OmeU` win, for films and events alike.
 * 2. Films only: `OV` plus a language other than DE/EN means a dub (`OV, LANG_UK` → Dub(Ukrainisch)).
 *    CineStar sets `OV` on its Ukrainian dubs, so `OV` alone does not mean original version.
 * 3. Films only: `LANG_DE` without `OV`/`OMU` → DF.
 *
 * Events without an `AUDIO_*` tag get no attribute claim: their tags are unreliable (the whole
 * "AROUND THE WORLD" festival is tagged `LANG_DE` although many films are foreign-language).
 * They are Unknown unless the name carries a marker like "(OV)".
 */
internal fun versionOf(codes: List<String>, name: String?, isEvent: Boolean): Version {
    val claims = attributeClaims(codes, isEvent) + name?.let(::nameClaims).orEmpty()
    // `takeUnless`: a single Unknown claim (an AUDIO_ value we don't know) still becomes Unknown with the full raw value.
    return claims.singleOrNull()?.takeUnless { it is Version.Unknown }
        ?: Version.Unknown(codes.rawVersion() ?: name.orEmpty())
}

private fun attributeClaims(codes: List<String>, isEvent: Boolean): Set<Version> {
    val audio = codes.filter { it.startsWith(AUDIO_PREFIX) }
    if (audio.isNotEmpty()) {
        return audio.map { Version.fromCommonToken(it.removePrefix(AUDIO_PREFIX)) ?: Version.Unknown(it) }.toSet()
    }
    if (isEvent) return emptySet()

    val dubLanguages = codes.filter { it.startsWith(LANG_PREFIX) }
        .map { it.removePrefix(LANG_PREFIX) }
        .filter { it !in nonDubLanguages }
    return when {
        "OV" in codes && dubLanguages.isNotEmpty() -> dubLanguages.map { Version.Dub(languageNames[it] ?: it) }.toSet()
        "LANG_DE" in codes && "OV" !in codes && "OMU" !in codes -> setOf(Version.DF)
        else -> emptySet()
    }
}

/** Claims of the parenthesised markers in a name. Markers like "(2026)", "(LIVE)" or "(Best of Cinema)" claim nothing. */
private fun nameClaims(name: String): Set<Version> =
    parenthesized.findAll(name).flatMap { markerClaims(it.groupValues[1]) }.toSet()

/**
 * Claims of one marker: "OV", "OmU", "ukr." or "ukr. OmeU".
 * A version token beats a language: "(ukr. OmeU)" is a Ukrainian original with English subtitles, not a dub.
 */
private fun markerClaims(marker: String): Set<Version> {
    val tokens = marker.split(' ', '/').filter { it.isNotBlank() }
    val versions = tokens.mapNotNull { Version.fromCommonToken(it) }.toSet()
    return versions.ifEmpty { tokens.mapNotNull { nameLanguages[it.lowercase()] }.map { Version.Dub(it) }.toSet() }
}

/**
 * The display title from `show.title`: HTML-unescaped, trimmed and without a trailing version marker
 * (event titles like "Saint Nicholas and the Lost Letter (ukr. OmeU)" carry one). Other brackets stay.
 */
internal fun cleanTitle(raw: String): String {
    val title = Parser.unescapeEntities(raw, false).trim()
    return title.withoutVersionMarkers().ifEmpty { title }
}

/** `tailrec`: the compiler turns this self-call into a loop, so it is a readable `while` without mutable state. */
private tailrec fun String.withoutVersionMarkers(): String {
    val marker = trailingParenthesized.find(this) ?: return this
    if (markerClaims(marker.groupValues[1]).isEmpty()) return this
    return removeRange(marker.range).withoutVersionMarkers()
}
