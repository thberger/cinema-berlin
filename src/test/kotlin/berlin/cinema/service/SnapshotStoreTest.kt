package berlin.cinema.service

import berlin.cinema.config.AppConfig
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.ProblemCause
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.Version
import berlin.cinema.module
import berlin.cinema.testsupport.FakeAdapter
import berlin.cinema.testsupport.FixedClock
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.fakeSources
import berlin.cinema.testsupport.showtime
import berlin.cinema.testsupport.snapshotOf
import berlin.cinema.testsupport.testCatalog
import berlin.cinema.testsupport.unreachable
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalTime
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class SnapshotStoreTest {

    @TempDir
    lateinit var dir: Path

    private val file get() = dir.resolve("snapshot.json")
    private val kant = CinemaId("kant-kino")

    /** Every kind of version, a stale cinema with problems, and optional fields both set and empty. */
    private val snapshot = snapshotOf(
        listOf(Version.DF, Version.OmU, Version.OmeU, Version.OV, Version.DFmeU, Version.Dub("Ukrainisch"), Version.Unknown("SV,x"))
            .mapIndexed { i, version -> showtime("fsk", "Мавка „$i“ \"x\"", "2026-11-28T1$i:15", version, setOf("Drama", "Horror")) }
            .let { it + it.first().copy(is3D = true, bookingUrl = "https://example.org/?a=1&b=2", rawVersion = "OmU,3D", sourceFilmId = "42") },
        outcomes = mapOf(Triple(SourceId.YORCK, kant, FixtureTime.TODAY) to CinemaOutcome.Stale("old", ProblemCause.DAY_DROPPED)),
    )

    @Test
    fun `what is saved comes back exactly, and no half-written file is left`() = runTest {
        SnapshotStore(dir.resolve("new/folder")).apply {
            save(snapshot)
            assertEquals(snapshot, load())
        }
        assertEquals(listOf("snapshot.json"), Files.list(dir.resolve("new/folder")).use { files -> files.map { it.fileName.toString() }.toList() })
    }

    @Test
    fun `no file, a broken one and another format are all just no snapshot`() = runTest {
        val store = SnapshotStore(dir)
        assertNull(store.load())

        store.save(snapshot)
        val good = Files.readString(file)
        for (bad in listOf("", "{", "[]", good.dropLast(10), good.replace("\"format\":1", "\"format\":99"), good.replace("\"YORCK\"", "\"NOWHERE\""))) {
            Files.writeString(file, bad)
            assertNull(store.load(), bad.take(30))
        }
    }

    @Test
    fun `a file from before causes existed can still be read`() = runTest {
        val store = SnapshotStore(dir)
        store.save(snapshot)
        Files.writeString(file, Files.readString(file).replace(Regex(""","cause":("DAY_DROPPED"|null)"""), ""))

        val old = assertNotNull(store.load())
        assertEquals(snapshot.days.mapValues { it.value.showtimes }, old.days.mapValues { it.value.showtimes })
        assertNull(old.days.getValue(FixtureTime.TODAY).coverage.getValue(kant).problems.first().cause)
    }

    @Test
    fun `a disk that can't be written to does not break anything`() = runTest {
        val notAFolder = Files.writeString(dir.resolve("occupied"), "x")

        SnapshotStore(notAFolder).save(snapshot)

        assertNull(SnapshotStore(notAFolder).load())
    }

    @Test
    fun `kept showtimes survive a restart with their time`() = runTest {
        val evening = buildSnapshot(
            RefreshTrigger.SCHEDULE, FixtureTime.NOW + 4.hours, FixtureTime.NOW + 4.hours, listOf(FixtureTime.TODAY), testCatalog.cinemas,
            listOf(unreachable(SourceId.BERLIN_DE, FixtureTime.TODAY)), previous = snapshot,
        )
        assertEquals(snapshot.finishedAt, evening.days.getValue(FixtureTime.TODAY).coverage.getValue(CinemaId("fsk")).keptFrom)

        SnapshotStore(dir).save(evening)
        assertEquals(evening, SnapshotStore(dir).load())
    }

    // ---------------------------------------------------------------- after a restart

    private fun service(scope: kotlinx.coroutines.CoroutineScope, clock: kotlin.time.Clock = FixtureTime.clock) =
        RefreshService({ emptyList() }, testCatalog, clock, scope, store = SnapshotStore(dir))

    @Test
    fun `a snapshot from the last planned run or later replaces the startup refresh, and keeps the cooldown`() = runTest {
        SnapshotStore(dir).save(snapshot)
        val service = service(backgroundScope)

        assertTrue(service.restore(lastPlannedRun = snapshot.startedAt))
        assertEquals(snapshot, service.snapshot.value)
        assertTrue(service.requestRefresh() is RefreshRequest.CoolingDown)
    }

    @Test
    fun `an older snapshot is shown, but refreshed`() = runTest {
        SnapshotStore(dir).save(snapshot)
        val service = service(backgroundScope)

        assertFalse(service.restore(lastPlannedRun = snapshot.startedAt + 1.seconds))
        assertEquals(snapshot, service.snapshot.value)
    }

    @Test
    fun `a snapshot in which no source delivered is not good enough`() = runTest {
        val dates = listOf(FixtureTime.TODAY, FixtureTime.TOMORROW)
        val empty = buildSnapshot(
            RefreshTrigger.SCHEDULE, FixtureTime.NOW, FixtureTime.NOW, dates, testCatalog.cinemas,
            dates.map { unreachable(SourceId.YORCK, it) }, previous = null,
        )
        SnapshotStore(dir).save(empty)

        assertFalse(service(backgroundScope).restore(lastPlannedRun = FixtureTime.NOW - 1.hours))
    }

    @Test
    fun `the last planned run is today's once its time has come, otherwise yesterday's`() {
        val twoPm = listOf(LocalTime(14, 0))
        assertEquals(Instant.parse("2026-11-28T13:00:00Z"), lastPlannedRun(FixtureTime.NOW, twoPm))
        assertEquals(Instant.parse("2026-11-28T13:00:00Z"), lastPlannedRun(Instant.parse("2026-11-28T13:00:00Z"), twoPm))
        assertEquals(Instant.parse("2026-11-27T13:00:00Z"), lastPlannedRun(Instant.parse("2026-11-28T08:00:00Z"), twoPm))
        // Across the change to summer time, 14:00 is an hour earlier in UTC.
        assertEquals(Instant.parse("2027-03-28T12:00:00Z"), lastPlannedRun(Instant.parse("2027-03-28T20:00:00Z"), twoPm))
    }

    @Test
    fun `the whole app - a restart in the evening keeps the afternoon's program and asks no site`() {
        val config = AppConfig.fromEnv(mapOf("DATA_DIR" to dir.toString()))
        val film = showtime("fsk", "Sentimental Value", "2026-11-28T23:30", Version.OmU, setOf("Drama"))
        val afternoon = FixedClock(Instant.parse("2026-11-28T13:00:00Z"))
        val evening = FixedClock(Instant.parse("2026-11-28T16:30:00Z")) // 17:30: the load at 14:00 is still the latest planned one

        testApplication {
            lateinit var refresh: RefreshService
            application { refresh = module(config, testCatalog, berlin.cinema.testsupport.programSources(listOf(film)), afternoon) }
            startApplication()
            withContext(Dispatchers.Default) { withTimeout(5.seconds) { while (refresh.isRefreshing || refresh.snapshot.value == null) delay(10) } }
        }

        // After the restart the sites have dropped the day; every request to one would be recorded.
        val sites = SourceId.entries.map { FakeAdapter(it) }
        testApplication {
            application { module(config, testCatalog, fakeSources(*sites.toTypedArray()), evening) }
            val response = client.get("/api/showtimes?until=23:45")
            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue("Sentimental Value" in response.bodyAsText())
        }
        assertEquals(emptyList(), sites.flatMap { it.calls })
    }

    @Test
    fun `the folder comes from DATA_DIR, or from Railway's volume`() {
        assertNull(AppConfig.fromEnv(emptyMap()).dataDir)
        assertEquals("/data", AppConfig.fromEnv(mapOf("RAILWAY_VOLUME_MOUNT_PATH" to "/data")).dataDir)
        assertEquals("/x", AppConfig.fromEnv(mapOf("RAILWAY_VOLUME_MOUNT_PATH" to "/data", "DATA_DIR" to "/x")).dataDir)
    }
}
