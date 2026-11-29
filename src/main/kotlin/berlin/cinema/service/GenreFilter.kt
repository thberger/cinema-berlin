package berlin.cinema.service

import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId

/**
 * Hand-maintained corrections for one genre term, from genre-rules.yaml.
 *
 * A plain class, not a `data class`: it normalises its input in the constructor, and a generated
 * `copy()` would let callers build instances that skip that step.
 *
 * @param synonyms further words that count as this genre ("grusel" for "horror").
 * @param related genres that often hide this one when berlin.de, which names only one genre per
 *   film, is the only source for a film ("thriller" for "horror"). Such films stay, flagged as unclear.
 * @param always titles that are always left out when this genre is excluded.
 * @param never titles that are never left out for this genre, whatever the sources say.
 */
class GenreTermRules(
    synonyms: Collection<String> = emptyList(),
    related: Collection<String> = emptyList(),
    always: Collection<String> = emptyList(),
    never: Collection<String> = emptyList(),
) {
    val synonyms: Set<String> = synonyms.normalizedSet(FilmText::normalize)
    val related: Set<String> = related.normalizedSet(FilmText::normalize)
    val always: Set<String> = always.normalizedSet(FilmText::titleKey)
    val never: Set<String> = never.normalizedSet(FilmText::titleKey)

    init {
        val both = this.always intersect this.never
        require(both.isEmpty()) { "Titles listed as both always and never excluded: ${both.joinToString()}" }
    }

    private fun Collection<String>.normalizedSet(normalize: (String) -> String): Set<String> =
        map(normalize).filterTo(mutableSetOf()) { it.isNotEmpty() }
}

/** The [GenreTermRules] of every genre term that has any; other terms simply have none. */
class GenreRules(byTerm: Map<String, GenreTermRules>) {
    private val byTerm: Map<String, GenreTermRules> = byTerm.mapKeys { FilmText.normalize(it.key) }

    fun forTerm(term: String): GenreTermRules = byTerm[FilmText.normalize(term)] ?: NO_RULES

    companion object {
        private val NO_RULES = GenreTermRules()
        val NONE = GenreRules(emptyMap())
    }
}

/**
 * Every genre the sources give for each film, over all cinemas and days of a snapshot, per
 * [FilmText.titleKey]. That is how a berlin.de cinema's film gets the secondary genres a chain
 * lists for the same title: berlin.de alone would say "Thriller", UCI says "Horrorfilm, Thriller".
 */
class TitleGenres private constructor(private val byTitle: Map<String, Map<String, Set<SourceId>>>) {

    /** Genre as written by the source → the sources that give it. Empty if no source names a genre. */
    fun of(title: String): Map<String, Set<SourceId>> = byTitle[FilmText.titleKey(title)].orEmpty()

    companion object {
        fun of(showtimes: Sequence<Showtime>): TitleGenres {
            val byTitle = mutableMapOf<String, MutableMap<String, MutableSet<SourceId>>>()
            for (showtime in showtimes) {
                // getOrPut is Kotlin's computeIfAbsent: fetch the inner map, creating it on first use.
                val genres = byTitle.getOrPut(FilmText.titleKey(showtime.filmTitle)) { mutableMapOf() }
                for (genre in showtime.genres) genres.getOrPut(genre) { mutableSetOf() } += showtime.source
            }
            return TitleGenres(byTitle)
        }
    }
}

/**
 * Why the genre filter excluded a film or doubts it. Structured rather than a sentence, so each
 * client can phrase it its own way (the web UI in German), while [message] serves logs and MCP.
 */
sealed interface GenreReason {
    val message: String

    /** A source lists [genre], which contains the excluded [term] or one of its synonyms. Excludes. */
    data class SourceGenre(val term: String, val genre: String, val sources: Set<SourceId>) : GenreReason {
        override val message get() = "genre '$genre' from ${sources.sortedBy { it.ordinal }.joinToString { it.displayName }}"
    }

    /** genre-rules.yaml lists the title under `always` for [term]. Excludes. */
    data class AlwaysExcluded(val term: String) : GenreReason {
        override val message get() = "always excluded as '$term' (genre-rules.yaml)"
    }

    /** No source gives any genre for the film. A doubt. */
    data object NoGenreKnown : GenreReason {
        override val message = "no source gives a genre"
    }

    /** The title contains [term], but no source lists it as a genre. A doubt. */
    data class TitleMentions(val term: String) : GenreReason {
        override val message get() = "title mentions '$term', but no source lists it as a genre"
    }

    /** berlin.de is the only source, and its single [genre] is one that often hides the term. A doubt. */
    data class OnlyBerlinDeGenre(val genre: String) : GenreReason {
        override val message get() = "only berlin.de's single genre is known: '$genre'"
    }
}

/** What the genre filter decided for one film title. */
sealed interface GenreVerdict {
    /** No excluded genre applies, or an override says to keep the film. */
    data object Keep : GenreVerdict

    /** Kept, but it might belong to an excluded genre. The result shows the [reasons] instead of deciding silently. */
    data class Unclear(val reasons: List<GenreReason>) : GenreVerdict

    /** Left out of the result; the result lists the title with the [reason]. */
    data class Exclude(val reason: GenreReason) : GenreVerdict
}

/**
 * Decides per film title whether the excluded genre [terms] apply.
 *
 * Per term, in this order:
 * 1. listed under `never` → keep; listed under `always` → exclude;
 * 2. a genre from any source contains the term or a synonym → exclude;
 * 3. no source gives any genre → unclear;
 * 4. the title itself contains the term ("Horrorfilmnacht") → unclear;
 * 5. only berlin.de's single genre is known and it is a related one ("Thriller") → unclear;
 * 6. otherwise keep.
 *
 * Over all terms, one exclusion wins; otherwise the unclear reasons are collected.
 */
class GenreFilter(terms: Set<String>, private val rules: GenreRules, private val genres: TitleGenres) {

    private val terms: List<String> = terms.map(FilmText::normalize).filter { it.isNotEmpty() }.distinct()

    fun verdictFor(title: String): GenreVerdict {
        if (terms.isEmpty()) return GenreVerdict.Keep
        val key = FilmText.titleKey(title)
        val known = genres.of(title)

        val verdicts = terms.map { verdictFor(it, key, known) }
        verdicts.firstOrNull { it is GenreVerdict.Exclude }?.let { return it }
        val reasons = verdicts.filterIsInstance<GenreVerdict.Unclear>().flatMap { it.reasons }.distinct()
        return if (reasons.isEmpty()) GenreVerdict.Keep else GenreVerdict.Unclear(reasons)
    }

    private fun verdictFor(term: String, key: String, known: Map<String, Set<SourceId>>): GenreVerdict {
        val termRules = rules.forTerm(term)
        val words = setOf(term) + termRules.synonyms
        // A local function: it reads `words` without being passed it, and is visible only here.
        fun String.isThisGenre() = FilmText.normalize(this).let { genre -> words.any { it in genre } }

        if (key in termRules.never) return GenreVerdict.Keep
        if (key in termRules.always) return GenreVerdict.Exclude(GenreReason.AlwaysExcluded(term))

        known.entries.firstOrNull { (genre, _) -> genre.isThisGenre() }?.let { (genre, sources) ->
            return GenreVerdict.Exclude(GenreReason.SourceGenre(term, genre, sources))
        }
        val onlyBerlinDe = known.isNotEmpty() && known.values.all { it == setOf(SourceId.BERLIN_DE) }
        val relatedGenre = known.keys.firstOrNull { genre -> termRules.related.any { it in FilmText.normalize(genre) } }
        return when {
            known.isEmpty() -> GenreVerdict.Unclear(listOf(GenreReason.NoGenreKnown))
            words.any { it in key } -> GenreVerdict.Unclear(listOf(GenreReason.TitleMentions(term)))
            onlyBerlinDe && relatedGenre != null -> GenreVerdict.Unclear(listOf(GenreReason.OnlyBerlinDeGenre(relatedGenre)))
            else -> GenreVerdict.Keep
        }
    }
}
