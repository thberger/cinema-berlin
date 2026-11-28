# Cinema Berlin

A Kotlin + Ktor service that collects today's showtimes from Berlin cinemas and serves them as a REST API, a small web UI and a remote MCP server for Claude.
The full brief is in [`kino-berlin-startprompt-en.md`](kino-berlin-startprompt-en.md), and the source research is in [`docs/sources.md`](docs/sources.md).

**Status:** Phase 2 (domain model and source adapters). The five adapters parse saved responses and are tested, but nothing fetches live yet. That starts in Phase 3 with the polite HTTP client and the refresh job. The only endpoint is `/health`.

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

Later phases add the source contact for the User-Agent, the refresh schedule and the WorkOS settings.

## Package layout (`src/main/kotlin/berlin/cinema/`)

Cinema master data lives in [`src/main/resources/cinemas.yaml`](src/main/resources/cinemas.yaml) (48 cinemas). Test fixtures (saved source responses) live in `src/test/resources/fixtures/<source>/`.

| Package | Content | Phase |
|---|---|---|
| `config` | `AppConfig` (environment variables), `CinemaCatalogLoader` (`cinemas.yaml`) | 1, 2 |
| `api` | HTTP routes (`/health`, later `/api/...`) and JSON setup | 1, 5 |
| `domain` | `Cinema`, `Showtime`, `Version`, `SourceResult`/`CinemaOutcome`, `CinemaCatalog` | 2 |
| `sources` | `SourceAdapter` contract, plus one package per source: `yorck`, `cinestar`, `uci`, `cinemaxx`, `berlinde` | 2–3 |
| `service` | `mergeSources` (chain first, berlin.de fallback); later refresh, cache, filters | 2–4 |
| `mcp` | MCP server over Streamable HTTP | 7 |
| `auth` | OAuth resource server (WorkOS AuthKit) | 8 |
