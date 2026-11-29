# Cinema Berlin

A Kotlin + Ktor service that collects today's showtimes from Berlin cinemas and serves them as a REST API, a small web UI and a remote MCP server for Claude.
The full brief is in [`kino-berlin-startprompt-en.md`](kino-berlin-startprompt-en.md), and the source research is in [`docs/sources.md`](docs/sources.md).

**Status:** Phase 3 (fetching, cache, scheduler). The service fetches all five sources at startup and every day at 14:00 Berlin time, and keeps the merged program for today and tomorrow in memory. The results show up in the log only so far: the only endpoint is `/health`, and the REST API follows in Phase 5.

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

## Package layout (`src/main/kotlin/berlin/cinema/`)

Cinema master data lives in [`src/main/resources/cinemas.yaml`](src/main/resources/cinemas.yaml) (48 cinemas). Test fixtures (saved source responses) live in `src/test/resources/fixtures/<source>/`.

| Package | Content | Phase |
|---|---|---|
| `config` | `AppConfig` (environment variables), `CinemaCatalogLoader` (`cinemas.yaml`) | 1, 2 |
| `api` | HTTP routes (`/health`, later `/api/...`) and JSON setup | 1, 5 |
| `domain` | `Cinema`, `Showtime`, `Version`, `SourceResult`/`CinemaOutcome`, `CinemaCatalog` | 2 |
| `sources` | `SourceAdapter` contract, the polite HTTP client (rate limit, retries, robots rules), plus one package per source: `yorck`, `cinestar`, `uci`, `cinemaxx`, `berlinde` | 2–3 |
| `service` | `mergeSources` (chain first, berlin.de fallback), `Refresher` (fetch plan), `RefreshService` (snapshot, cooldown), daily schedule; later filters | 2–4 |
| `mcp` | MCP server over Streamable HTTP | 7 |
| `auth` | OAuth resource server (WorkOS AuthKit) | 8 |
