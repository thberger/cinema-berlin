package berlin.cinema.config

import berlin.cinema.domain.Chain
import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaCatalog
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.SourceId
import com.charleskorn.kaml.Yaml
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Reads cinemas.yaml into a [CinemaCatalog].
 *
 * The YAML is first decoded into private DTOs that mirror the file one to one, and then mapped
 * to the domain model. The domain classes stay free of serialization annotations, and file-format
 * details (string IDs, lowercase chain names) don't leak into the rest of the code.
 */
object CinemaCatalogLoader {

    fun loadDefault(): CinemaCatalog {
        val text = requireNotNull(javaClass.getResource("/cinemas.yaml")) { "cinemas.yaml not found on the classpath" }
            .readText()
        return parse(text)
    }

    fun parse(yaml: String): CinemaCatalog =
        CinemaCatalog(Yaml.default.decodeFromString(CinemasFile.serializer(), yaml).cinemas.map { it.toDomain() })

    @Serializable
    private data class CinemasFile(val cinemas: List<CinemaEntry>)

    @Serializable
    private data class CinemaEntry(
        val id: String,
        val name: String,
        val berlinDeName: String,
        val address: String,
        val district: String,
        val ortsteil: String,
        val insideRing: Boolean,
        val chain: ChainEntry,
        val chainId: String? = null,
        val berlinDeId: String,
        val notes: String = "",
    ) {
        fun toDomain(): Cinema {
            val chainSource = chain.domain.source
            require(chainId == null || chainSource != null) { "Cinema $id has a chainId but chain $chain has no source" }
            return Cinema(
                id = CinemaId(id),
                name = name,
                district = district,
                ortsteil = ortsteil,
                insideRing = insideRing,
                chain = chain.domain,
                address = address,
                // buildMap + `?.let` adds the chain entry only when both the chain source and the ID exist.
                externalIds = buildMap {
                    put(SourceId.BERLIN_DE, berlinDeId)
                    chainSource?.let { source -> chainId?.let { put(source, it) } }
                },
            )
        }
    }

    /** The YAML spells chains in lowercase. @SerialName maps each spelling to an enum entry. */
    @Serializable
    private enum class ChainEntry(val domain: Chain) {
        @SerialName("yorck") YORCK(Chain.YORCK),
        @SerialName("cinestar") CINESTAR(Chain.CINESTAR),
        @SerialName("uci") UCI(Chain.UCI),
        @SerialName("cinemaxx") CINEMAXX(Chain.CINEMAXX),
        @SerialName("cineplex") CINEPLEX(Chain.CINEPLEX),
        @SerialName("independent") INDEPENDENT(Chain.INDEPENDENT),
    }
}
