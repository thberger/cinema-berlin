package berlin.cinema.sources.berlinde

/**
 * The only two kinds of berlin.de pages the adapter requests. Both are allowed by robots.txt;
 * `trefferliste.php` (the per-date search) and `/stadtplan` are disallowed and never requested.
 */
internal object BerlinDeUrls {
    private const val BASE = "https://www.berlin.de/kino/_bin"

    /** One cinema's program: every listed day, from today to the end of the film week. */
    fun cinemaPage(cinemaId: String): String = "$BASE/kinodetail.php/$cinemaId"

    /** One film's details (genre). Also used as the showtime's link, because berlin.de has no booking pages. */
    fun filmPage(filmId: String): String = "$BASE/filmdetail.php/$filmId/"
}
