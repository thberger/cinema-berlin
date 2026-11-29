# Cinema Berlin

A Kotlin + Ktor service that collects today's showtimes from Berlin cinemas and serves them as a REST API, a small web UI and a remote MCP server for Claude.
The full brief is in [`kino-berlin-startprompt-en.md`](kino-berlin-startprompt-en.md), and the source research is in [`docs/sources.md`](docs/sources.md).

**Status:** Phase 4 (filters and queries). The service fetches all five sources at startup and every day at 14:00 Berlin time, and keeps the merged program for today and tomorrow in memory. The search behind the coming REST API, web UI and MCP tools is done, but not reachable yet: the only endpoint is `/health`, and the REST API follows in Phase 5.

## Run locally

Requires a JDK (any version from 17 up runs Gradle). The build uses a JDK 21 toolchain, which Gradle downloads if it is missing.

```bash
./gradlew run
```

```bash
curl http://localhost:8080/health
```

Run the tests with `./gradlew test`.

## Configuration (environment variables)

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | `8080` | HTTP port (Railway sets it) |
| `PUBLIC_BASE_URL` | `http://localhost:$PORT` | Public URL of the service, without a trailing slash |
| `LOG_FORMAT` | `plain` | `plain` for readable lines, `json` for structured logs (one JSON object per line) |
| `SOURCE_CONTACT` | none | How cinema sites can reach you (e-mail address or URL). It goes into the User-Agent; set it in production. Without it, the service logs a warning |
| `REFRESH_AT` | `14:00` | Berlin wall-clock time of the daily refresh |
| `REFRESH_COOLDOWN_MINUTES` | `15` | On-demand refreshes within this time after the last one are ignored |
| `REFRESH_ON_STARTUP` | `true` | Fetch right after startup (the cache is in memory). Set it to `false` while developing, to spare the sources on every restart |

Phase 8 adds the WorkOS settings.

## How fetching works

- **When:** at startup, every day at 14:00, and on demand (with a cooldown). Each refresh fetches today and tomorrow and replaces the previous result completely.
- **What:** the four chain sources and berlin.de at the same time, then berlin.de again only for chain cinemas whose chain had no current data. A cold start makes about 230 requests and takes about 6 minutes, because it also loads film details for the genres (up to 150 berlin.de film pages). Later refreshes make about 40.
- **Politely:** one shared HTTP client with an identifying User-Agent, at least 1 s between two requests to the same host (2 s for berlin.de), retries with backoff for 5xx, 429 and network errors, timeouts, and gzip. Booking hosts and robots.txt-disallowed paths are blocked in the client, redirects included. There is no HTTP cache, deliberately (see [`docs/sources.md`](docs/sources.md) §8).

## How searching works

One query (`ShowtimeQuery`) serves the REST API, the web UI and MCP. Every part is optional:

| Part | Default | Meaning |
|---|---|---|
| `date` | today | The program day. Only today and tomorrow are held; other days come back as missing, never as empty |
| `from` | now (today), 00:00 (later day) | Earliest start |
| `minLead` | 15 min | How far ahead of now a showing must start. Started showings never appear |
| `until` | `from` + 2 h; the whole day for a later day without `from` | Latest start, inclusive. A time before 06:00 earlier than `from` is the night after (`from 20:00 until 01:00`) |
| `area` | all | `inside_ring`, or Bezirke/Ortsteile in any spelling (`Kreuzberg`, `neukoelln`, `Charlottenburg-Wilmersdorf`) |
| `film` | all | Part of the title, a few typos allowed (`nosfertau` finds *Nosferatu*) |
| `versions` | all | `DF`, `OmU`, `OmeU`, `OV`, `DFmeU`, `Dub`, `Unknown` |
| `excludeGenres` | `horror` | Matched as part of a genre name, so `horror` also catches *Horrorfilm* and *Horrorkomödie* |

**The horror filter** looks at all genres of a title from every source, so a berlin.de cinema's film also gets the secondary genres a chain lists for it. Hand corrections go into [`src/main/resources/genre-rules.yaml`](src/main/resources/genre-rules.yaml): titles to always or never exclude, synonyms (*Gruselfilm*), and related genres. Films the filter can't decide stay in the result and are listed as unclear, with the reason:
- no source gives any genre (sneak previews, events),
- the title mentions the genre, but no source lists it (*The Rocky Horror Picture Show*),
- only berlin.de's single genre is known and it is a related one (*Thriller*, *Mystery*).

Each result also lists the excluded titles with their reason, the cinemas in the area without current data, the berlin.de fallbacks, and the time of the data.

## Package layout (`src/main/kotlin/berlin/cinema/`)

Cinema master data lives in [`src/main/resources/cinemas.yaml`](src/main/resources/cinemas.yaml) (48 cinemas), the genre filter's hand corrections in [`genre-rules.yaml`](src/main/resources/genre-rules.yaml). Test fixtures (saved source responses) live in `src/test/resources/fixtures/<source>/`.

| Package | Content | Phase |
|---|---|---|
| `config` | `AppConfig` (environment variables), `CinemaCatalogLoader` (`cinemas.yaml`), `GenreRulesLoader` (`genre-rules.yaml`) | 1, 2, 4 |
| `api` | HTTP routes (`/health`, later `/api/...`) and JSON setup | 1, 5 |
| `domain` | `Cinema`, `Showtime`, `Version`/`VersionKind`, `SourceResult`/`CinemaOutcome`, `CinemaCatalog` | 2, 4 |
| `sources` | `SourceAdapter` contract, the polite HTTP client (rate limit, retries, robots rules), plus one package per source: `yorck`, `cinestar`, `uci`, `cinemaxx`, `berlinde` | 2–3 |
| `service` | `mergeSources` (chain first, berlin.de fallback), `Refresher` (fetch plan), `RefreshService` (snapshot, cooldown), daily schedule, `ShowtimeSearch` (query, time window, area, film search, genre filter) | 2–4 |
| `mcp` | MCP server over Streamable HTTP | 7 |
| `auth` | OAuth resource server (WorkOS AuthKit) | 8 |
