package berlin.cinema.domain

/**
 * Our own stable key for a cinema, e.g. `kant-kino` (the `id` in cinemas.yaml).
 *
 * A `value class` gives type safety at zero runtime cost: on the JVM a `CinemaId` is just a
 * `String`, but the compiler won't let you pass a film title where a cinema ID is expected.
 */
@JvmInline
value class CinemaId(val value: String) {
    init {
        require(value.isNotBlank()) { "CinemaId must not be blank" }
    }

    override fun toString(): String = value
}

/** The sites we read showtimes from. An enum, not a value class: the set is fixed and known at compile time. */
enum class SourceId(val host: String, val displayName: String) {
    YORCK("www.yorck.de", "Yorck"),
    CINESTAR("www.cinestar.de", "CineStar"),
    UCI("www.uci-kinowelt.de", "UCI"),
    CINEMAXX("www.cinemaxx.de", "CinemaxX"),
    BERLIN_DE("www.berlin.de", "berlin.de"),
}

/**
 * Who operates a cinema. [source] is the chain's own site, if we have an adapter for it.
 * Cineplex and independent cinemas are only covered by berlin.de.
 */
enum class Chain(val source: SourceId?) {
    YORCK(SourceId.YORCK),
    CINESTAR(SourceId.CINESTAR),
    UCI(SourceId.UCI),
    CINEMAXX(SourceId.CINEMAXX),
    CINEPLEX(null),
    INDEPENDENT(null),
}
