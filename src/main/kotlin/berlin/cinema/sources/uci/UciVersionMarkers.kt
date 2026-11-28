package berlin.cinema.sources.uci

import berlin.cinema.domain.Version

/**
 * The `data-version` attribute of one UCI performance, e.g. `screenx|ov|2d|706|465`.
 *
 * It is an unordered set of tokens: at most one language (`ov`, `omu`, `omeu`; none means German),
 * formats (`2d`, `3d`, `imax`, `isens`, `screenx`) and numeric attribute codes explained in the page
 * legend (`465` GRETA app, `619` Sonderveranstaltung, `578` Tamil with English subtitles, …).
 */
internal class UciVersionMarkers(val raw: String) {

    val tokens: Set<String> = raw.split('|').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

    val is3D: Boolean = THREE_D in tokens

    private val languages: Set<Version> = tokens.mapNotNull(Version::fromCommonToken).toSet()

    val version: Version = when (languages.size) {
        // No language token means German, except at special events: opera and ballet broadcasts or
        // Indian films come without one (e.g. "Tosca" `2d|619|289`, "Ramayana" `2d|619`), so DF would be a guess.
        0 -> if (SPECIAL_EVENT in tokens) Version.Unknown(raw) else Version.DF
        1 -> languages.single()
        else -> Version.Unknown(raw)
    }

    /**
     * Tokens that are neither a language, a known format nor a numeric legend code. They are tolerated,
     * but worth a warning: a new language token would otherwise silently be read as DF.
     */
    val unknownTokens: Set<String> = tokens.filterNot { token ->
        token in KNOWN_FORMATS || token.all(Char::isDigit) || Version.fromCommonToken(token) != null
    }.toSet()

    override fun toString(): String = raw

    private companion object {
        const val THREE_D = "3d"
        const val SPECIAL_EVENT = "619"

        /** Formats seen in the data or offered by the site's version filter (`xl`, `buttkicker`). */
        val KNOWN_FORMATS = setOf("2d", THREE_D, "imax", "isens", "screenx", "xl", "buttkicker")
    }
}
