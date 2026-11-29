package berlin.cinema.config

import berlin.cinema.service.GenreRules
import berlin.cinema.service.GenreTermRules
import com.charleskorn.kaml.Yaml
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * Reads genre-rules.yaml into [GenreRules].
 *
 * kaml's default configuration is strict: an unknown key such as a misspelt `alway:` fails the
 * start instead of silently doing nothing. That matters for a file someone edits by hand.
 */
object GenreRulesLoader {

    fun loadDefault(): GenreRules {
        val text = requireNotNull(javaClass.getResource("/genre-rules.yaml")) { "genre-rules.yaml not found on the classpath" }
            .readText()
        return parse(text)
    }

    /** The whole file is a map from genre term to its rules, so there is no wrapper class for the top level. */
    fun parse(yaml: String): GenreRules {
        val entries = Yaml.default.decodeFromString(MapSerializer(String.serializer(), TermEntry.serializer()), yaml)
        return GenreRules(entries.mapValues { (term, entry) -> entry.toDomain(term) })
    }

    @Serializable
    private data class TermEntry(
        val synonyms: List<String> = emptyList(),
        val related: List<String> = emptyList(),
        val always: List<String> = emptyList(),
        val never: List<String> = emptyList(),
    ) {
        fun toDomain(term: String): GenreTermRules = try {
            GenreTermRules(synonyms, related, always, never)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("genre-rules.yaml, '$term': ${e.message}", e)
        }
    }
}
