package berlin.cinema.domain

/**
 * Read-only lookup over all known cinemas.
 *
 * Adapters use it to turn a source's own cinema ID (e.g. Yorck "1019") into our [CinemaId].
 * Lookups are precomputed maps, so the class is cheap to query and safe to share between coroutines.
 */
class CinemaCatalog(val cinemas: List<Cinema>) {

    private val byId: Map<CinemaId, Cinema> = cinemas.associateBy { it.id }

    private val byExternalId: Map<Pair<SourceId, String>, Cinema> =
        cinemas.flatMap { cinema -> cinema.externalIds.map { (source, externalId) -> (source to externalId) to cinema } }
            .toMap()

    init {
        require(byId.size == cinemas.size) { "Duplicate cinema IDs in the catalog" }
        require(byExternalId.size == cinemas.sumOf { it.externalIds.size }) { "Duplicate external IDs in the catalog" }
    }

    /** `operator fun get` enables index syntax: `catalog[CinemaId("kant-kino")]`. */
    operator fun get(id: CinemaId): Cinema? = byId[id]

    fun byExternalId(source: SourceId, externalId: String): Cinema? = byExternalId[source to externalId]

    /** All cinemas that [source] lists, i.e. that have an external ID for it. */
    fun listedBy(source: SourceId): List<Cinema> = cinemas.filter { source in it.externalIds }
}
