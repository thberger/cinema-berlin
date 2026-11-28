package berlin.cinema.sources.yorck

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import org.jsoup.parser.Parser

/**
 * Yorck's JSON carries many fields we don't need (images, texts, Contentful metadata).
 * `coerceInputValues` turns an explicit `null` (e.g. `"sessions": null`) into the property's default.
 */
internal val yorckJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

internal const val YORCK_BASE_URL = "https://www.yorck.de"

/** `element.at("pageProps", "film")` walks nested objects; null as soon as a key is missing or a value isn't an object. */
internal fun JsonElement?.at(vararg path: String): JsonElement? =
    path.fold(this) { current, key -> (current as? JsonObject)?.get(key) }

/** A JSON string, or the strings of a JSON array, trimmed and without blanks. Yorck's label fields use both shapes. */
internal fun JsonElement?.strings(): List<String> = when (this) {
    is JsonArray -> flatMap { it.strings() }
    is JsonPrimitive -> if (isString) listOfNotNull(content.trim().ifEmpty { null }) else emptyList()
    else -> emptyList()
}

/**
 * Decodes one entry of a list, or returns null and reports why. One malformed film must not
 * cost us the other 122, so lists are decoded element by element.
 *
 * `inline` + `reified` keeps the type argument at runtime, so callers write `decodeOrNull<FilmEntry>(…)`.
 */
internal inline fun <reified T> JsonElement.decodeOrNull(onError: (String) -> Unit): T? =
    try {
        yorckJson.decodeFromJsonElement<T>(this)
    } catch (e: SerializationException) {
        onError(e.message ?: "malformed entry")
        null
    }

/** Display title: HTML entities resolved, surrounding whitespace removed (Yorck has `"Creepy Crypt "`). */
internal fun String.cleanTitle(): String? = Parser.unescapeEntities(this, false).trim().ifEmpty { null }

/** Slugs and build IDs go into URLs, so only plain URL-safe tokens are accepted. */
private val urlToken = Regex("[A-Za-z0-9_-]+")

internal fun String.isUrlToken(): Boolean = urlToken.matches(this)
