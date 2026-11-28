package berlin.cinema.sources.uci

/**
 * URLs on uci-kinowelt.de.
 *
 * A program URL needs the cinema's slug as well as its site ID, and cinemas.yaml only stores the site ID.
 * So the Berlin slugs live here (taken from the site's own `cinema-list` JSON).
 */
internal object UciSite {

    const val BASE_URL = "https://www.uci-kinowelt.de/"

    private val slugsBySiteId = mapOf(
        "82" to "berlin-east-side-gallery", // UCI Luxe Mercedes Platz
        "43" to "berlin-gropius-passagen",
        "44" to "berlin-am-eastgate",
    )

    /** The list view ("Vorstellungsansicht"): the whole program of one cinema, one block per film. `null` for an unknown site. */
    fun programUrl(siteId: String): String? =
        slugsBySiteId[siteId]?.let { slug -> "${BASE_URL}kinoprogramm/$slug/$siteId/list" }

    /**
     * Booking link for one performance. The booking host sits behind a Cloudflare bot check,
     * so this URL is only ever handed out as a link, never requested.
     */
    fun bookingUrl(perfId: String, siteId: String): String =
        "https://buchung.uci-kinowelt.de/?perf_id=$perfId&site_id=$siteId"
}
