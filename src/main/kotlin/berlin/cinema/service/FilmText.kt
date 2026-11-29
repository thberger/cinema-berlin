package berlin.cinema.service

import java.text.Normalizer

/**
 * Text comparison for film titles, district names and genres.
 *
 * Sources spell the same thing differently: "Die Tribute von Panem – Sunrise" vs. "Die Tribute von
 * Panem: Sunrise", "Freddy’s" vs. "Freddy's", "Mädchen" vs. "Maedchen". Everything that compares
 * names goes through [normalize], so these differences never matter.
 *
 * An `object` is a singleton: these are pure functions without state, so there is nothing to
 * construct or inject.
 */
object FilmText {

    private val transliterations = mapOf('ä' to "ae", 'ö' to "oe", 'ü' to "ue", 'ß' to "ss")
    private val combiningMarks = Regex("""\p{Mn}+""")
    private val apostrophes = Regex("""['’ʼ`´]""")
    private val separators = Regex("""[^\p{L}\p{N}]+""")
    private val trailingYear = Regex("""\s*\((?:18|19|20)\d{2}\)\s*$""")

    /**
     * Lowercase, German umlauts transliterated ("ä" → "ae", the way people type them without an
     * umlaut key), other accents removed ("é" → "e"), apostrophes dropped and any other punctuation
     * turned into single spaces: `"Freddy’s Nächte – Teil 2"` → `"freddys naechte teil 2"`.
     */
    fun normalize(text: String): String {
        // NFC first, so an "ä" sent as "a" + combining diaeresis is one character the map can see.
        // buildString + a loop instead of four chained replace() calls: one pass, one StringBuilder.
        val transliterated = buildString {
            for (char in Normalizer.normalize(text, Normalizer.Form.NFC).lowercase()) append(transliterations[char] ?: char)
        }
        return Normalizer.normalize(transliterated, Normalizer.Form.NFD)
            .replace(combiningMarks, "")
            .replace(apostrophes, "")
            .replace(separators, " ")
            .trim()
    }

    /**
     * The key that identifies a film across sources and in genre-rules.yaml: [normalize]d, without a
     * trailing year. berlin.de writes "Goldrausch (1925)" where a chain writes "Goldrausch".
     */
    fun titleKey(title: String): String = normalize(title.replace(trailingYear, ""))

    /**
     * True if [title] matches what someone typed as [query]: either as a plain substring
     * ("panem", "tribute von"), or word by word, each query word found in some title word with a
     * few typos allowed in longer words ("nosfertau" finds "Nosferatu"). A blank query matches all.
     */
    fun matchesFilm(title: String, query: String): Boolean {
        val wanted = normalize(query)
        if (wanted.isEmpty()) return true
        val normalizedTitle = normalize(title)
        if (wanted in normalizedTitle) return true

        val titleWords = normalizedTitle.split(' ')
        return wanted.split(' ').all { word -> titleWords.any { similar(word, it) } }
    }

    /** Short words must match exactly: one typo in "dune" would already find "june" and "tune". */
    private fun typosAllowed(word: String): Int = when (word.length) {
        in 0..4 -> 0
        in 5..8 -> 1
        else -> 2
    }

    private fun similar(queryWord: String, titleWord: String): Boolean {
        if (queryWord in titleWord) return true
        val allowed = typosAllowed(queryWord)
        if (allowed == 0) return false
        // Also against the start of the title word, because people often type only the beginning.
        return editDistance(queryWord, titleWord) <= allowed ||
            (titleWord.length > queryWord.length && editDistance(queryWord, titleWord.take(queryWord.length)) <= allowed)
    }

    /**
     * Optimal string alignment distance: insertions, deletions, substitutions and swaps of two
     * neighbouring letters ("fertau" → "feratu") each count as one edit. Three rolling rows instead
     * of a full matrix, because titles are short and this runs for every title on every query.
     */
    internal fun editDistance(a: String, b: String): Int {
        var beforePrevious = IntArray(b.length + 1)
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var best = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = minOf(best, beforePrevious[j - 2] + 1)
                }
                current[j] = best
            }
            // Rotate the rows; the oldest one is reused as the next current row.
            val recycled = beforePrevious
            beforePrevious = previous
            previous = current
            current = recycled
        }
        return previous[b.length]
    }
}
