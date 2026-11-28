package berlin.cinema.sources.cinemaxx

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.SourceId
import berlin.cinema.testsupport.Fixtures
import berlin.cinema.testsupport.testCatalog
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Raw CinemaxX responses captured on 2026-11-28 around 22:40 (see FixtureTime). */
internal object CinemaxxFixtures {
    /** `showingDate=2026-11-29`: 32 films, 84 sessions. */
    val tomorrow: String get() = Fixtures.text("cinemaxx/tomorrow-2026-11-29.json")

    /** `showingDate=2026-11-28` at 22:40: only the 11 sessions from 22:30 on are left. */
    val todayLateEvening: String get() = Fixtures.text("cinemaxx/today-late-evening-2026-11-28.json")

    /** `showingDate=2026-12-03`: `{"result":[],...}`, the new film week isn't out yet. */
    val notPublished: String get() = Fixtures.text("cinemaxx/not-published-2026-12-03.json")

    /** No `showingDate`: every date up to 2027-06, including the after-midnight Avengers sessions. */
    val allDates: String get() = Fixtures.text("cinemaxx/all-dates-after-midnight.json")
}

internal val potsdamerPlatz: Cinema =
    requireNotNull(testCatalog.byExternalId(SourceId.CINEMAXX, "1107")) { "CinemaxX 1107 missing in cinemas.yaml" }

/**
 * The all-dates response cut down to the showing groups of [date], i.e. what a per-date request
 * for [date] returns. Derived in memory, so the fixture file itself stays untouched.
 */
internal fun String.onlyGroupsOn(date: LocalDate): String = editResult { films ->
    films.mapNotNull { element ->
        val film = element.jsonObject
        val groups = film.getValue("showingGroups").jsonArray
            .filter { it.jsonObject["date"]?.jsonPrimitive?.content?.startsWith(date.toString()) == true }
        if (groups.isEmpty()) null else JsonObject(film + ("showingGroups" to JsonArray(groups)))
    }
}

/** Every film listed twice, as a (hypothetical) buggy response would. */
internal fun String.withEveryFilmTwice(): String = editResult { films -> films + films }

private fun String.editResult(edit: (List<JsonElement>) -> List<JsonElement>): String {
    val root = Json.parseToJsonElement(this).jsonObject
    val films = edit(root.getValue("result").jsonArray)
    return JsonObject(root + ("result" to JsonArray(films))).toString()
}
