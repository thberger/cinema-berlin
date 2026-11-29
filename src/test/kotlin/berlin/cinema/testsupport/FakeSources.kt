package berlin.cinema.testsupport

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.service.Sources
import berlin.cinema.sources.SourceAdapter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

/**
 * An adapter that answers with [answer] and records which cinemas it was asked for, call by call.
 * By default every cinema is `Current` and empty on every date.
 */
class FakeAdapter(
    override val id: SourceId,
    private val answer: suspend (dates: List<LocalDate>, cinemas: List<Cinema>) -> List<SourceResult> = { dates, cinemas ->
        dates.map { date -> fetched(id, date, cinemas.associate { it.id to CinemaOutcome.Current(emptyList()) }) }
    },
) : SourceAdapter {
    val calls = mutableListOf<List<CinemaId>>()

    override suspend fun fetch(dates: List<LocalDate>, cinemas: List<Cinema>): List<SourceResult> {
        calls += cinemas.map { it.id }
        return answer(dates, cinemas)
    }
}

val CHAIN_SOURCES = listOf(SourceId.YORCK, SourceId.CINESTAR, SourceId.UCI, SourceId.CINEMAXX)

/** Four chain fakes and a berlin.de fake; pass an adapter to replace the default fake for its source. */
fun fakeSources(vararg replacements: FakeAdapter): Sources {
    val byId = replacements.associateBy { it.id }
    return Sources(
        chains = CHAIN_SOURCES.map { byId[it] ?: FakeAdapter(it) },
        berlinDe = byId[SourceId.BERLIN_DE] ?: FakeAdapter(SourceId.BERLIN_DE),
    )
}

fun fetched(source: SourceId, date: LocalDate, cinemas: Map<CinemaId, CinemaOutcome>, at: Instant = FixtureTime.NOW) =
    SourceResult.Fetched(source, date, at, cinemas)

fun unreachable(source: SourceId, date: LocalDate, reason: String = "HTTP 503", at: Instant = FixtureTime.NOW) =
    SourceResult.Unreachable(source, date, at, reason)

/**
 * Fakes in which every source lists exactly the showings of [program] that it gives for its own
 * cinemas. If [gate] is set, the Yorck fetch waits for it, so a test can watch a running refresh.
 */
fun programSources(program: List<Showtime>, gate: CompletableDeferred<Unit>? = null): Sources =
    fakeSources(
        *SourceId.entries.map { source ->
            FakeAdapter(source) { dates, cinemas ->
                if (source == SourceId.YORCK) gate?.await()
                dates.map { date ->
                    fetched(source, date, cinemas.associate { cinema ->
                        cinema.id to CinemaOutcome.Current(program.filter { it.cinemaId == cinema.id && it.source == source && it.start.date == date })
                    })
                }
            }
        }.toTypedArray(),
    )
