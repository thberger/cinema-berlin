package berlin.cinema.domain

/** A cinema from our master data (cinemas.yaml). District and ring always come from here, never from a source. */
data class Cinema(
    val id: CinemaId,
    val name: String,
    /** Bezirk, e.g. "Friedrichshain-Kreuzberg". */
    val district: String,
    /** Ortsteil, e.g. "Kreuzberg". */
    val ortsteil: String,
    val insideRing: Boolean,
    val chain: Chain,
    val address: String,
    /** This cinema's ID at every source that lists it, e.g. `BERLIN_DE → "30208"`, `YORCK → "1019"`. */
    val externalIds: Map<SourceId, String>,
) {
    /**
     * The source that takes precedence for this cinema: its chain's own site if we have an adapter
     * for it, otherwise berlin.de.
     *
     * A computed property (`get() =`) instead of a stored field: it is derived from
     * [chain] and [externalIds], so it can never get out of sync with them.
     */
    val primarySource: SourceId
        get() = chain.source?.takeIf { it in externalIds } ?: SourceId.BERLIN_DE

    fun externalId(source: SourceId): String? = externalIds[source]
}
