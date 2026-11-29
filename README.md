# Cinema Berlin

A Kotlin + Ktor service that collects today's showtimes from Berlin cinemas and serves them as a REST API, a small web UI and a remote MCP server for Claude.
The full brief is in [`kino-berlin-startprompt-en.md`](kino-berlin-startprompt-en.md), and the source research is in [`docs/sources.md`](docs/sources.md).

**Status:** Phase 6 (web UI). The service fetches all five sources at startup and every day at 14:00 Berlin time, keeps the merged program for today and tomorrow in memory, and serves it as a JSON API under `/api` and as a web page at `/`. MCP follows in Phase 7.

## Run locally

Requires a JDK (any version from 17 up runs Gradle). The build uses a JDK 21 toolchain, which Gradle downloads if it is missing.

```bash
./gradlew run
```

```bash
curl http://localhost:8080/health
```

```bash
curl "http://localhost:8080/api/showtimes?area=inside_ring&lead=15&until=22:30"
```

Then open http://localhost:8080/ for the web UI. Run the tests with `./gradlew test`.

For work on the UI (or later MCP), run the app with made-up showtimes instead of the cinema sites, so restarts cost the sources nothing:

```bash
./gradlew runDemo
```

The demo data covers every state the page shows: horror that is filtered out, films with an unclear genre, a berlin.de fallback, a cinema without current data, and the "no data yet" state in the first 3 seconds after a start. It lives in the test sources (`src/test/kotlin/berlin/cinema/dev/DemoServer.kt`) and never ships.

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

## Web UI

A single page at `/`: plain HTML, CSS and JavaScript in [`src/main/resources/web/`](src/main/resources/web/), no build step and no framework. Vanilla JavaScript rather than htmx, because the API returns JSON and the brief rules out rendering showtimes on the server; htmx would need a client-side template layer on top.

- **Data:** only from the REST API (`/api/showtimes`, `/api/cinemas`). The page has no other data path.
- **Filters in the URL:** the page's query parameters are exactly those of `GET /api/showtimes`, so a bookmark is a saved search, e.g. `/?lead=15&area=inside_ring&versions=OmU,OmeU,OV`. A test checks that the page uses no parameter the API doesn't know.
- **Layout:** showtimes in half-hour blocks with sticky headings; each row has time, film (linked to the source's page), cinema and Ortsteil, a version badge, and markers for 3D, an unclear genre and a berlin.de fallback. The footer lists sources that aren't current, cinemas without current data, and the excluded and unclear titles with their reasons.
- **Phone first:** readable at 375 px without horizontal scrolling, 44 px tap targets, 16 px inputs (no zoom on iOS). Light and dark follow `prefers-color-scheme`.
- **States:** "no data yet" after a start (retries by itself), API unreachable, a bad filter in a bookmark (with a reset), and no showings in the window.
- **Fresh:** reloads every two minutes and when the page comes back into view, so started showings drop out.
- **Nothing external:** no CDN, font service or tracker. A strict Content Security Policy makes the browser enforce that. Text answers are gzipped (a whole day shrinks from about 190 KB).

## REST API

All responses are JSON and carry `Cache-Control: no-store`, because every answer depends on the current time. Berlin wall-clock times are ISO local date-times (`2026-11-29T19:30`), points in time are UTC instants (`2026-11-29T13:17:42Z`).

| Endpoint | Answer |
|---|---|
| `GET /api/showtimes?…` | The showings in the window, chronological, plus the applied query, excluded and unclear titles, cinemas without current data (`gaps`), days the service doesn't hold, and the state of every source. `503` with `Retry-After` until the first refresh after a start is done; `400` with the parameter's name for a bad value or an unknown parameter |
| `GET /api/cinemas` | The 48 cinemas, and the Bezirke with their Ortsteile for the area filter |
| `GET /api/sources/status` | Per source: state (`current`, `partial`, `stale`, `unreachable`), last fetch, last success, counts, problems and warnings. Also whether a refresh is running, the last one, and the next daily one |
| `POST /api/refresh` | Starts a refresh: `202` `started` or `already_running`; `429` `cooling_down` with `Retry-After` within 15 min of the last one |

Why a title was excluded or is unclear comes structured, so each client can phrase it: a `code` (`source_genre`, `always_excluded`, `no_genre`, `title_mentions`, `only_berlin_de_genre`) with `genre`, `term` and `sources` where they apply, plus the same in English as `message`.

## How searching works

One query (`ShowtimeQuery`) serves the REST API, the web UI and MCP. Every part is optional; the first column is the query parameter of `GET /api/showtimes`. Lists may be comma-separated or repeated (`versions=OmU,OV`).

| Parameter | Default | Meaning |
|---|---|---|
| `date` | today | `today`, `tomorrow` or `2026-11-29`. Only today and tomorrow are held; other days come back as missing, never as empty |
| `from` | now (today), 00:00 (later day) | Earliest start, `19:30` |
| `lead` | 15 | Minutes ahead of now a showing must start (0–720). Started showings never appear |
| `until` | `from` + 2 h; the whole day for a later day without `from` | Latest start, inclusive. A time before 06:00 earlier than `from` is the night after (`from=20:00&until=01:00`) |
| `area` | `all` | `inside_ring`, or Bezirke/Ortsteile in any spelling (`Kreuzberg`, `neukoelln`, `Charlottenburg-Wilmersdorf`) |
| `film` | all | Part of the title, a few typos allowed (`nosfertau` finds *Nosferatu*) |
| `versions` | all | `DF`, `OmU`, `OmeU`, `OV`, `DFmeU`, `Dub`, `Unknown` |
| `excludeGenres` | `horror` | Matched as part of a genre name, so `horror` also catches *Horrorfilm* and *Horrorkomödie*. `none` (or empty) switches the filter off |

**The horror filter** looks at all genres of a title from every source, so a berlin.de cinema's film also gets the secondary genres a chain lists for it. Hand corrections go into [`src/main/resources/genre-rules.yaml`](src/main/resources/genre-rules.yaml): titles to always or never exclude, synonyms (*Gruselfilm*), and related genres. Films the filter can't decide stay in the result and are listed as unclear, with the reason:
- no source gives any genre (sneak previews, events),
- the title mentions the genre, but no source lists it (*The Rocky Horror Picture Show*),
- only berlin.de's single genre is known and it is a related one (*Thriller*, *Mystery*).

Each result also lists the excluded titles with their reason, the cinemas in the area without current data, the berlin.de fallbacks, and the time of the data.

## Package layout (`src/main/kotlin/berlin/cinema/`)

Cinema master data lives in [`src/main/resources/cinemas.yaml`](src/main/resources/cinemas.yaml) (48 cinemas), the genre filter's hand corrections in [`genre-rules.yaml`](src/main/resources/genre-rules.yaml), the web UI in [`src/main/resources/web/`](src/main/resources/web/). Test fixtures (saved source responses) live in `src/test/resources/fixtures/<source>/`.

| Package | Content | Phase |
|---|---|---|
| `config` | `AppConfig` (environment variables), `CinemaCatalogLoader` (`cinemas.yaml`), `GenreRulesLoader` (`genre-rules.yaml`) | 1, 2, 4 |
| `api` | HTTP routes (`/health`, `/api/...`), query parameter parsing, the JSON shapes (DTOs), JSON setup, the web UI route and compression | 1, 5, 6 |
| `domain` | `Cinema`, `Showtime`, `Version`/`VersionKind`, `SourceResult`/`CinemaOutcome`, `CinemaCatalog` | 2, 4 |
| `sources` | `SourceAdapter` contract, the polite HTTP client (rate limit, retries, robots rules), plus one package per source: `yorck`, `cinestar`, `uci`, `cinemaxx`, `berlinde` | 2–3 |
| `service` | `mergeSources` (chain first, berlin.de fallback), `Refresher` (fetch plan), `RefreshService` (snapshot, cooldown), daily schedule, `ShowtimeSearch` (query, time window, area, film search, genre filter) | 2–4 |
| `mcp` | MCP server over Streamable HTTP | 7 |
| `auth` | OAuth resource server (WorkOS AuthKit) | 8 |
