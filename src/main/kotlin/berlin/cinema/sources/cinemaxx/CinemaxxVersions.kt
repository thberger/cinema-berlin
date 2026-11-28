package berlin.cinema.sources.cinemaxx

import berlin.cinema.domain.Version

/** Version, 3D flag and raw markers of one session, read from its `attributes[]`. */
internal data class SessionFormat(
    val version: Version,
    val is3D: Boolean,
    /** Version/format attribute values as sent, comma-separated (e.g. "german,om-u"), or null if there are none. */
    val raw: String?,
)

// Attribute values we act on, lowercased. Matching is case-insensitive because the API's casing varies.
private const val GERMAN = "german"
private const val ENGLISH = "english"
private const val ENGLISH_SUBTITLES = "englische-untertitel"
private const val OM_U = "om-u"
private const val THREE_D = "3d"

/** On every session at 1107, so it says nothing about the version. */
private const val SINGLE_SEAT = "single-seat"

/**
 * Maps session attributes to a [SessionFormat] (docs/sources.md §5, cinemaxx.md §5):
 *
 * | Language markers                                  | Version     |
 * |---------------------------------------------------|-------------|
 * | `om-u` (+ `german` and/or an original language)   | OmU         |
 * | `englische-untertitel` + only original languages  | OmeU        |
 * | only `german`                                     | DF          |
 * | only `english`                                    | OV          |
 * | anything else (conflicting, unseen or missing)    | Unknown(raw)|
 *
 * `german` + `om-u`: every one of the 11 `om-u` sessions in the samples also carries `german`
 * (Ramayana, the Met Opera broadcasts, ...), so here `german` names the subtitle language and
 * `om-u` wins. The raw markers stay in [SessionFormat.raw]. `om-u` together with `english` or
 * `englische-untertitel` really is contradictory and becomes [Version.Unknown].
 *
 * `3d` sets [SessionFormat.is3D]. Unknown attribute values (`epic`, `atmos`, new ones) are ignored.
 */
internal fun List<AttributeDto>.toSessionFormat(): SessionFormat {
    val raw = rawMarkers()
    val values = mapNotNull { it.normalizedValue }.toSet()
    val markers = LanguageMarkers(
        spoken = filter { it.isLanguage }.mapNotNull { it.normalizedValue }.toSet() - ENGLISH_SUBTITLES,
        omU = OM_U in values,
        englishSubtitles = ENGLISH_SUBTITLES in values,
    )
    return SessionFormat(
        version = markers.version() ?: Version.Unknown(raw ?: "no language attribute"),
        is3D = THREE_D in values,
        raw = raw,
    )
}

/**
 * The language-relevant markers of one session. [spoken] holds the `Language` attributes except
 * `englische-untertitel`: `german`, `english` or an original language such as `telugu`.
 */
private data class LanguageMarkers(val spoken: Set<String>, val omU: Boolean, val englishSubtitles: Boolean) {

    private val onlyOriginalLanguages: Boolean
        get() = spoken.isNotEmpty() && GERMAN !in spoken && ENGLISH !in spoken

    /** `null` means "no reliable decision". `takeIf` turns a version into null when its condition fails. */
    fun version(): Version? = when {
        omU -> Version.OmU.takeIf { !englishSubtitles && ENGLISH !in spoken }
        englishSubtitles -> Version.OmeU.takeIf { onlyOriginalLanguages }
        spoken == setOf(GERMAN) -> Version.DF
        spoken == setOf(ENGLISH) -> Version.OV
        else -> null
    }
}

private val AttributeDto.normalizedValue: String?
    get() = value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

private val AttributeDto.isLanguage: Boolean
    get() = attributeType.equals("Language", ignoreCase = true)

/** `Movie` attributes ("Community Screening", "oper") describe the event, not the version, so they are left out. */
private fun List<AttributeDto>.rawMarkers(): String? =
    filterNot { it.attributeType.equals("Movie", ignoreCase = true) || it.normalizedValue == SINGLE_SEAT }
        .mapNotNull { it.value?.trim()?.takeIf(String::isNotEmpty) }
        .joinToString(",")
        .ifEmpty { null }
