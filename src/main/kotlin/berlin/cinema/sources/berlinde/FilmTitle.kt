package berlin.cinema.sources.berlinde

import berlin.cinema.domain.Version

/**
 * A film title from a cinema page, split into the display title and the 3D flag.
 *
 * berlin.de appends the version of the film's *first* row to the title ("Wie verhext (OmU)"), and its
 * casing can differ from the time cells ("(DFmenglU)" vs. "(DFmEnglU)"). So the title loses that suffix,
 * and each showing takes its version from its own time instead. 3D is part of the title on berlin.de
 * ("Wie verhext 3D", with its own film ID), so it becomes [is3D].
 */
internal data class FilmTitle(val display: String, val is3D: Boolean) {

    companion object {
        private val trailingBrackets = Regex("""\s*\(([^()]*)\)$""")
        private val trailing3D = Regex("""\s+3D$""", RegexOption.IGNORE_CASE)

        /** [text] is already HTML-unescaped (Jsoup's `text()` does that), e.g. "Goldrausch (1925) (OmU)". */
        fun parse(text: String): FilmTitle {
            val withoutVersion = text.trim().withoutTrailingVersion()
            val is3D = trailing3D.containsMatchIn(withoutVersion)
            return FilmTitle(display = withoutVersion.replace(trailing3D, ""), is3D = is3D)
        }

        /** Removes one trailing "(…)" if it is a known version token. Other brackets stay: "(1925)", "(7)". */
        private fun String.withoutTrailingVersion(): String {
            val match = trailingBrackets.find(this) ?: return this
            val isVersion = Version.fromCommonToken(match.groupValues[1]) != null
            return if (isVersion) removeRange(match.range) else this
        }
    }
}
