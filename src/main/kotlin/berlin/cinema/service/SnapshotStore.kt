package berlin.cinema.service

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.ProblemCause
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.Version
import berlin.cinema.domain.VersionKind
import berlin.cinema.domain.kind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.time.Instant

/**
 * Keeps the latest [Snapshot] in a file, so a restart doesn't lose the program of the day: sites such
 * as berlin.de may have dropped the current day by then, and it can't be fetched again.
 *
 * A problem with the file never stops the service. It only means what it meant before there was a
 * file: the program is fetched again. The file is replaced in one step (written next to it, then
 * moved), so a crash while writing leaves the old one intact.
 */
class SnapshotStore(directory: Path) {

    private val log = LoggerFactory.getLogger(SnapshotStore::class.java)
    private val file = directory.resolve("snapshot.json")

    /** Null if there is no file, or it can't be read, or an older version of the service wrote it. */
    fun load(): Snapshot? {
        if (!Files.exists(file)) return null
        return try {
            json.decodeFromString(SavedSnapshot.serializer(), Files.readString(file)).toDomain()
        } catch (e: IOException) {
            log.warn("Can't read {}: {}", file, e.toString())
            null
        } catch (e: IllegalArgumentException) { // also SerializationException and unknown enum names
            log.warn("Ignoring {}: not a snapshot this version understands ({})", file, e.message?.lineSequence()?.first())
            null
        }
    }

    /** Suspends on [Dispatchers.IO], whose threads are meant to wait for a disk. */
    suspend fun save(snapshot: Snapshot) = withContext(Dispatchers.IO) {
        try {
            Files.createDirectories(file.parent)
            val fresh = file.resolveSibling("snapshot.json.tmp")
            Files.writeString(fresh, json.encodeToString(SavedSnapshot.serializer(), SavedSnapshot.of(snapshot)))
            Files.move(fresh, file, ATOMIC_MOVE, REPLACE_EXISTING)
            Unit
        } catch (e: IOException) {
            log.warn("Can't save the showtimes to {}; a restart will fetch them again: {}", file, e.toString())
        }
    }

    private companion object {
        // Strict on purpose: an unknown or missing field means the format changed, and then the file is ignored.
        val json = Json { encodeDefaults = true }
    }
}

/*
 * The file format. Separate from the domain classes, like the API's DTOs: the domain stays free of
 * serialization annotations, and a change there can't silently change the file.
 */

private const val FORMAT = 1

@Serializable
private data class SavedSnapshot(
    val format: Int,
    val trigger: RefreshTrigger,
    val startedAt: String,
    val finishedAt: String,
    val days: List<SavedDay>,
    val sources: List<SavedSource>,
) {
    fun toDomain(): Snapshot {
        require(format == FORMAT) { "format $format instead of $FORMAT" }
        return Snapshot(
            trigger = trigger,
            startedAt = Instant.parse(startedAt),
            finishedAt = Instant.parse(finishedAt),
            days = days.map { it.toDomain() }.associateBy { it.date },
            sources = sources.map { it.toDomain() }.associateBy { it.source },
        )
    }

    companion object {
        fun of(snapshot: Snapshot) = SavedSnapshot(
            format = FORMAT,
            trigger = snapshot.trigger,
            startedAt = snapshot.startedAt.toString(),
            finishedAt = snapshot.finishedAt.toString(),
            days = snapshot.days.values.map { SavedDay.of(it) },
            sources = snapshot.sources.values.map { SavedSource.of(it) },
        )
    }
}

@Serializable
private data class SavedDay(val date: String, val showtimes: List<SavedShowtime>, val coverage: List<SavedCoverage>) {
    fun toDomain() = DaySchedule(
        date = LocalDate.parse(date),
        showtimes = showtimes.map { it.toDomain() },
        coverage = coverage.map { it.toDomain() }.associateBy { it.cinemaId },
    )

    companion object {
        fun of(day: DaySchedule) =
            SavedDay(day.date.toString(), day.showtimes.map { SavedShowtime.of(it) }, day.coverage.values.map { SavedCoverage.of(it) })
    }
}

/** [versionDetail] is the language of a dub, or the raw marker of an unknown version. */
@Serializable
private data class SavedShowtime(
    val cinema: String,
    val title: String,
    val start: String,
    val version: VersionKind,
    val versionDetail: String?,
    val is3D: Boolean,
    val genres: Set<String>,
    val source: SourceId,
    val fetchedAt: String,
    val sourceFilmId: String?,
    val bookingUrl: String?,
    val rawVersion: String?,
) {
    fun toDomain() = Showtime(
        cinemaId = CinemaId(cinema),
        filmTitle = title,
        start = LocalDateTime.parse(start),
        version = when (version) {
            VersionKind.DF -> Version.DF
            VersionKind.OMU -> Version.OmU
            VersionKind.OMEU -> Version.OmeU
            VersionKind.OV -> Version.OV
            VersionKind.DFMEU -> Version.DFmeU
            VersionKind.DUB -> Version.Dub(versionDetail.orEmpty())
            VersionKind.UNKNOWN -> Version.Unknown(versionDetail.orEmpty())
        },
        is3D = is3D,
        genres = genres,
        source = source,
        fetchedAt = Instant.parse(fetchedAt),
        sourceFilmId = sourceFilmId,
        bookingUrl = bookingUrl,
        rawVersion = rawVersion,
    )

    companion object {
        fun of(showtime: Showtime): SavedShowtime {
            val version = showtime.version
            return SavedShowtime(
                cinema = showtime.cinemaId.value,
                title = showtime.filmTitle,
                start = showtime.start.toString(),
                version = version.kind,
                versionDetail = when (version) {
                    is Version.Dub -> version.language
                    is Version.Unknown -> version.raw
                    else -> null
                },
                is3D = showtime.is3D,
                genres = showtime.genres,
                source = showtime.source,
                fetchedAt = showtime.fetchedAt.toString(),
                sourceFilmId = showtime.sourceFilmId,
                bookingUrl = showtime.bookingUrl,
                rawVersion = showtime.rawVersion,
            )
        }
    }
}

@Serializable
private data class SavedCoverage(val cinema: String, val primary: SourceId, val used: SourceId?, val problems: List<SavedProblem>, val keptFrom: String? = null) {
    fun toDomain() = CinemaCoverage(
        CinemaId(cinema), primary, used,
        problems.map { SourceProblem(it.source, it.kind, it.reason, it.cause) },
        keptFrom?.let(Instant::parse),
    )

    companion object {
        fun of(coverage: CinemaCoverage) = SavedCoverage(
            coverage.cinemaId.value,
            coverage.primarySource,
            coverage.usedSource,
            coverage.problems.map { SavedProblem(it.source, it.kind, it.reason, it.cause) },
            coverage.keptFrom?.toString(),
        )
    }
}

/** [cause], like `keptFrom` above, has a default, so files written before it existed can still be read. */
@Serializable
private data class SavedProblem(val source: SourceId, val kind: SourceProblem.Kind, val reason: String, val cause: ProblemCause? = null)

@Serializable
private data class SavedSource(
    val source: SourceId,
    val state: SourceStatus.State,
    val fetchedAt: String,
    val lastSuccessAt: String?,
    val current: Int,
    val notYetPublished: Int,
    val stale: Int,
    val unreachable: Int,
    val unreachableDates: Int,
    val problems: List<String>,
    val warnings: List<String>,
) {
    fun toDomain() = SourceStatus(
        source = source,
        state = state,
        fetchedAt = Instant.parse(fetchedAt),
        lastSuccessAt = lastSuccessAt?.let(Instant::parse),
        outcomes = OutcomeCounts(current, notYetPublished, stale, unreachable, unreachableDates),
        problems = problems,
        warnings = warnings,
    )

    companion object {
        fun of(status: SourceStatus) = SavedSource(
            source = status.source,
            state = status.state,
            fetchedAt = status.fetchedAt.toString(),
            lastSuccessAt = status.lastSuccessAt?.toString(),
            current = status.outcomes.current,
            notYetPublished = status.outcomes.notYetPublished,
            stale = status.outcomes.stale,
            unreachable = status.outcomes.unreachable,
            unreachableDates = status.outcomes.unreachableDates,
            problems = status.problems,
            warnings = status.warnings,
        )
    }
}
