package berlin.cinema.domain

/**
 * Language version of a showing. 3D is not a version; it is the separate flag [Showtime.is3D].
 *
 * A `sealed interface` lists every possible case in this one file. A `when (version)` over it
 * needs no `else` branch, and adding a new case makes the compiler point at every `when` that
 * has to handle it. `data object` gives the singleton cases a readable `toString()` ("OmU").
 */
sealed interface Version {
    /** Short label for the UI and for MCP output. */
    val label: String

    /** German version (Deutsche Fassung). Sources with no version marker mean this. */
    data object DF : Version {
        override val label = "DF"
    }

    /** Original version with German subtitles. */
    data object OmU : Version {
        override val label = "OmU"
    }

    /** Original version with English subtitles (also written OmenglU). */
    data object OmeU : Version {
        override val label = "OmeU"
    }

    /** Original version without subtitles. */
    data object OV : Version {
        override val label = "OV"
    }

    /** German version with English subtitles (berlin.de: DFmEnglU). */
    data object DFmeU : Version {
        override val label = "DFmeU"
    }

    /** Dubbed into a language that is neither German nor the original, e.g. CineStar's Ukrainian dubs. */
    data class Dub(val language: String) : Version {
        override val label get() = "Dub ($language)"
    }

    /** The source's markers didn't allow a reliable decision. [raw] keeps them for display and debugging. */
    data class Unknown(val raw: String) : Version {
        override val label get() = "?"
    }

    companion object {
        /**
         * Maps the version tokens that several sources share, ignoring case and surrounding
         * brackets/spaces. Returns `null` for anything else, so each adapter can apply its own
         * rules before falling back to [Unknown].
         */
        fun fromCommonToken(token: String): Version? =
            when (token.trim().removeSurrounding("(", ")").trim().lowercase()) {
                "df", "deutsch" -> DF
                "omu" -> OmU
                "omeu", "omenglu" -> OmeU
                "ov" -> OV
                "dfmenglu", "dfmeu" -> DFmeU
                else -> null
            }
    }
}
