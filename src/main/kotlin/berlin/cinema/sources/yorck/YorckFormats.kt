package berlin.cinema.sources.yorck

import berlin.cinema.domain.Version

/** What a session's `formats` tags say about the showing. */
internal data class YorckFormat(
    val version: Version,
    val is3D: Boolean,
    /** The tags as Yorck sent them, comma-separated (e.g. "OmU,SV"); null if there were none. */
    val raw: String?,
    /** Tags we have never seen. They are ignored for the version and reported as a warning. */
    val unknownTags: List<String>,
)

/**
 * Maps Yorck's `formats` tags (e.g. `["3D", "DF"]`) to our [Version] model (docs/sources.md §5).
 *
 * The list mixes three kinds of tags: language versions (`DF`, `OmU`, …), the `3D` flag, and event
 * or series tags (`SV`, `Sneak`, `Festival`, `Mongay`, …) that say nothing about the language.
 * Exactly one language gives that version. No language tag (e.g. a bare `Sneak`) or two different
 * ones (seen: `OmU,DF` and `OmU,OmeU`) give [Version.Unknown], because guessing would be wrong half the time.
 */
internal object YorckFormats {

    /** Language tags from the site's own whitelist that the shared tokens don't cover. Not seen in the wild yet. */
    private val yorckLanguageTags: Map<String, Version> = mapOf(
        "omdeu" to Version.OmU,
        "70mmde" to Version.DF,
        "70mmov" to Version.OV,
    )

    /** Known event and series tags, lowercase. `KF` = children's film, `SV` = special screening. */
    private val eventTags: Set<String> =
        setOf("kf", "sv", "sneak", "festival", "lesung", "creepy c", "mongay", "inthemood")

    fun classify(formats: List<String>): YorckFormat {
        val tags = formats.map { it.trim() }.filter { it.isNotEmpty() }
        val languages = tags.mapNotNull(::languageOf).distinct()
        val raw = tags.joinToString(",")
        return YorckFormat(
            // singleOrNull() is null for zero *and* for several elements: both mean "can't tell".
            version = languages.singleOrNull() ?: Version.Unknown(raw),
            is3D = tags.any { it.is3DTag() },
            raw = raw.ifEmpty { null },
            unknownTags = tags.filter { languageOf(it) == null && !it.is3DTag() && it.lowercase() !in eventTags },
        )
    }

    private fun languageOf(tag: String): Version? =
        Version.fromCommonToken(tag) ?: yorckLanguageTags[tag.lowercase()]

    private fun String.is3DTag(): Boolean = equals("3D", ignoreCase = true)
}
