package berlin.cinema.testsupport

import berlin.cinema.config.CinemaCatalogLoader
import berlin.cinema.domain.CinemaCatalog
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import kotlinx.datetime.LocalDate
import kotlin.time.Clock
import kotlin.time.Instant

/** Saved source responses under src/test/resources/fixtures/. Unit tests never make live requests. */
object Fixtures {
    fun text(path: String): String =
        requireNotNull(Fixtures::class.java.getResource("/fixtures/$path")) { "Missing fixture: fixtures/$path" }
            .readText(Charsets.UTF_8)
}

/**
 * All fixtures were captured on Saturday 2026-11-28 between 22:35 and 23:00 Berlin time.
 * Tests run "as if" it were 22:40 that evening.
 */
object FixtureTime {
    val TODAY = LocalDate(2026, 11, 28)
    val TOMORROW = LocalDate(2026, 11, 29)

    /** 2026-11-28 22:40 Berlin time (CET = UTC+1). */
    val NOW: Instant = Instant.parse("2026-11-28T21:40:00Z")

    val clock: Clock = FixedClock(NOW)
}

/** A clock frozen at [instant], so tests don't depend on when they run. */
class FixedClock(private val instant: Instant) : Clock {
    override fun now(): Instant = instant
}

/** An HttpClient whose responses come from [handler] instead of the network (Ktor's MockEngine). */
fun mockHttpClient(handler: MockRequestHandler): HttpClient = HttpClient(MockEngine(handler))

/** The real cinemas.yaml, so adapter tests use the same IDs as production. */
val testCatalog: CinemaCatalog by lazy { CinemaCatalogLoader.loadDefault() }
