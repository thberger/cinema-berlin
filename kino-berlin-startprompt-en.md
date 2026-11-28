# Claude Code Kickoff Prompt: Berlin Cinema Showtimes Service (Kotlin + Ktor, MCP, Railway)

## Goal

Build a backend service in **Kotlin with Ktor** that reliably collects current showtimes from Berlin cinemas, normalizes them, and exposes them through two interfaces:

1. a small **REST API** (for testing and my own clients),
2. a small **HTML web UI** served by the same application that shows today's films on a webpage and gets all its data from the REST API,
3. a **remote MCP server** (Streamable HTTP) that I will add to Claude as a custom connector.

The MCP server is secured with **OAuth 2.1 via WorkOS AuthKit**. Deployment to **Railway** via Dockerfile.

A typical question the service should answer: *"Which films start today inside the S-Bahn ring, at least 15 minutes from now and until about 22:30, excluding horror, with the language version (OmU/OV/German dub)?"*

## About me

I'm an experienced backend developer (Java, Spring, Kotlin) and want to use this project to learn **really good, idiomatic Kotlin**. Please:

- write idiomatic Kotlin: coroutines, `sealed` hierarchies, `value class` for IDs, `data class`, extension functions, null safety instead of Optionals, no Java-style code;
- briefly explain non-obvious language features in a code comment or in your reply, including why the solution is idiomatic;
- avoid unnecessary magic and heavy frameworks (no Spring). Where dependency injection is needed, use Koin or plain constructor injection.

## Approach in phases

Work in clear phases and pause after each one so I can review.

### Phase 0 – Source research (before writing code)

Investigate every source and document the findings in `docs/sources.md`:

- How do the showtimes get into the page (static HTML, embedded JSON such as `__NEXT_DATA__`, a JSON API loaded later)?
- Which endpoints, parameters, and response formats exist?
- What do `robots.txt` and the terms of use say? **Do not fetch sources that disallow scraping in robots.txt**; mark them as "excluded" in the docs instead.
- How current is the data (from which day, how many days ahead)?

Always prefer official or dynamically loaded **JSON endpoints** over HTML parsing. Verify the current structure yourself; don't rely on assumptions from this prompt.

Sources to investigate:

| Source | Covers | Known notes |
|---|---|---|
| **cinestar.de** | CineStar Cubix am Alexanderplatz, Kino in der KulturBrauerei | On berlin.de these cinemas are often days out of date → query Cinestar directly. |
| **yorck.de** | Yorck, Passage, Neues Off, Rollberg, Babylon Kreuzberg, Odeon, delphi LUX, Kant Kino, Filmtheater am Friedrichshain, International, Delphi Filmpalast, Cinema Paris, Capitol Dahlem, Blauer Stern | Next.js site. Film pages `/filme/<slug>` list times per cinema for the day marked "Heute dd.mm.". Cinema pages `/kinos/<slug>` mix all days in the weekly schedule → unusable. There is probably a JSON source behind the site – look for it. The overview `/filme` lists all films with genre. |
| **uci-kinowelt.de** | UCI Luxe Mercedes Platz | Look for an API. |
| **cinemaxx.de** | CinemaxX Potsdamer Platz | Look for an API. |
| **berlin.de/kino** | Almost all Berlin cinemas, including arthouse | Fallback source for everything without its own chain. HTML tables per film, dates formatted like `Sa, 28.11.26`, version in parentheses after the time (`20:00 (OmU)`), no suffix = German version. Cinema page: `https://www.berlin.de/kino/_bin/kinodetail.php/<ID>`, film page: `.../filmdetail.php/<FilmID>`. Some cinemas are days out of date there. |

Already known to be unusable: filmstarts.de, kino.de, zoopalast-berlin.de (blocked or disallowed by robots.txt). Zoo Palast is covered via berlin.de.

### Phase 1 – Project scaffold

- Gradle with Kotlin DSL, version catalog (`libs.versions.toml`), JVM 21.
- Modules or packages: `domain`, `sources` (one adapter per source), `service`, `api` (REST), `mcp`, `auth`.
- Libraries (check the current stable version of each):
  - Ktor server (Netty or CIO) and Ktor client with content negotiation,
  - kotlinx.serialization, kotlinx.datetime (time zone always `Europe/Berlin`),
  - Ksoup or Jsoup for HTML,
  - the official **MCP Kotlin SDK** (`io.modelcontextprotocol:kotlin-sdk`) with the Streamable HTTP transport,
  - logging with Logback, structured logs.
- A `/health` endpoint for Railway.

### Phase 2 – Domain model and adapters

A shared model, for example:

```kotlin
@JvmInline value class CinemaId(val value: String)

data class Cinema(
    val id: CinemaId,
    val name: String,
    val district: String,
    val insideRing: Boolean,
    val chain: Chain,
)

data class Showtime(
    val cinemaId: CinemaId,
    val filmTitle: String,
    val start: LocalDateTime,      // Europe/Berlin
    val version: Version,          // DF, OmU, OmeU, OV, unknown
    val genres: Set<String>,
    val source: SourceId,
    val fetchedAt: Instant,
)
```

- Every adapter implements a shared interface, e.g. `suspend fun fetch(date: LocalDate): SourceResult`. Model errors, stale data, and partial success as a `sealed` result instead of propagating exceptions.
- **Date validation is mandatory:** every adapter must verify that the returned data actually contains the requested date. If it doesn't, mark the result as "stale" rather than returning old times.
- **Deduplication:** when a cinema comes from several sources (e.g. Kant Kino via Yorck and berlin.de), the chain source takes precedence over berlin.de.
- Normalize versions: `OmU` (original with German subtitles), `OmeU`/`OmenglU` (original with English subtitles), `OV` (original version), German version (`DF` or no suffix), and `3D` as a separate flag.

### Phase 3 – Fetching, cache, scheduler

- Polite scraping: a custom User-Agent with a contact address, a per-host rate limit (e.g. at most 1 request per second), retries with backoff, timeouts.
- A background job (coroutine) that fetches all sources for today and tomorrow every 30–60 minutes and keeps the results in memory (e.g. Caffeine or a simple `ConcurrentHashMap` with timestamps). Postgres on Railway is optional for later; not needed at first.
- Respect the upstream's HTTP caching, but no caching proxy in between. Send `Cache-Control: no-cache` if needed.
- Track status per source: last successful fetch and whether its data is current or stale.

### Phase 4 – Filters and queries

A central query with:

- `date` (default: today), `from` (default: now), `minLeadMinutes` (e.g. 15), `until` (default: from + 2 h),
- `area`: `inside_ring`, one or more districts, or `all`,
- `film` (substring, fuzzy),
- `versions` (e.g. OmU/OV only),
- `excludeGenres` (default: horror).

**Horror filter:** use the genres from the sources, including secondary genres (Yorck, for example, lists "Science Fiction, Horror, Action"). Add a maintainable override list in a config file (title → always exclude / never exclude). Flag unclear cases in the result instead of deciding silently.

**Cinema master data** lives in a `cinemas.yaml` file or a Kotlin object (name, district, inside ring yes/no, source, IDs). Known berlin.de IDs:

- Inside the ring: Babylon Mitte 30161, Central 30170, Hackesche Höfe 30203, International 30206, CineStar Cubix 32139, Acud 30151 (unverified), KulturBrauerei 30245, Filmtheater am Friedrichshain 30195, Lichtblick 30219, Kino Intimes 30207, UCI Luxe Mercedes Platz 37112, Tilsiter-Lichtspiele 30235, B-ware! 35211 (unverified), Yorck 30202, fsk 30200, Moviemento 30223, Sputnik Südstern 31975, Neues Off 30224, Passage 30228, Rollberg 30231, Wolf 38197, Odeon 30227, Xenon 30246, Eva-Lichtspiele 30189, Bundesplatz-Kino 30166, Zoo Palast 30241, Delphi Filmpalast 30184, delphi LUX 36969, Kant Kino 30208, Filmkunst 66 30191, Cinema Paris 30173, KLICK 37946, CinemaxX 30176. Babylon Kreuzberg: ID unknown, covered via Yorck.
- Outside the ring: Cosima 30183, Adria 30152, Blauer Stern 30162, Toni & Tonino 30201, Union Friedrichshagen 34524, Arsenal 38567.
- IDs can be checked via `https://www.berlin.de/kino/_bin/azkino.php?firstchar=<letter>`.

### Phase 5 – REST API

- `GET /api/showtimes?…` with the filter parameters from phase 4,
- `GET /api/cinemas`,
- `GET /api/sources/status` (when each source was last current).

Responses as JSON, sorted chronologically. Always include which cinemas or sources were stale or unreachable.

Design the API so the web UI from phase 6 needs nothing else: every filter the UI offers must be a query parameter, and the response must contain everything the UI displays (including source status and filtered-out titles).

### Phase 6 – Web UI

A small HTML page that shows the films of the day. I'm a backend developer, not a frontend expert, so keep it simple and maintainable:

- **No frontend build step and no SPA framework.** Plain HTML, CSS, and a small amount of vanilla JavaScript (or htmx if it clearly makes things simpler – explain the choice). Served by Ktor as static resources, e.g. at `/`.
- The page loads its data **exclusively via the REST API** (`GET /api/showtimes`, `GET /api/cinemas`, `GET /api/sources/status`) with `fetch`. No server-side rendering of showtime data and no separate data path.
- Content:
  - a header with the date and the current time window,
  - showtimes in chronological time blocks (e.g. "20:30–21:00"), each row: time, film, cinema, version badge (OmU/OV/OmeU/German),
  - a compact filter bar: lead time (e.g. 0/15/30 min), time window end, area (inside ring / all / district), version (all / OmU+OV only), "exclude horror" toggle (on by default), film search,
  - a footer section listing stale or unreachable sources and filtered-out titles.
- Filters are reflected in the URL query string so I can bookmark or share a view (e.g. `/?lead=15&area=inside_ring&versions=OmU,OV`).
- **Mobile first:** I mostly use it on my phone. Readable at 375 px width, no horizontal scrolling, large tap targets.
- Light and dark mode via `prefers-color-scheme`.
- Clear loading and error states (e.g. "API not reachable", "no showtimes in this window").
- Optional auto-refresh every few minutes so past start times drop out.
- No external CDNs or trackers; everything is served by the app itself.

### Phase 7 – MCP server

A remote MCP server over **Streamable HTTP**, e.g. at `/mcp`, using the official Kotlin SDK. Tools:

- `list_showtimes` – same parameters as the REST query. Compact output that is easy for an LLM to read: time, film, cinema, version, plus a list of stale sources and filtered-out titles.
- `list_cinemas` – cinemas with district and ring assignment.
- `where_is_film_playing` – for questions like "Where is film X playing today from 8 pm?".
- `source_status` – freshness of each source.

Write good tool descriptions and parameter schemas so that Claude uses the tools correctly.

### Phase 8 – OAuth 2.1 with WorkOS AuthKit

The MCP server is an **OAuth resource server** according to the current MCP authorization specification; WorkOS AuthKit is the authorization server. Check the current WorkOS docs on "MCP"/"AuthKit" and the current MCP specification before implementing. Expected building blocks:

- `GET /.well-known/oauth-protected-resource` (Protected Resource Metadata, RFC 9728) pointing to the AuthKit domain as the authorization server.
- On `/mcp` without a valid token: `401` with a `WWW-Authenticate` header pointing to the resource metadata.
- Bearer JWT validation with Ktor Auth (JWT): verify the signature via WorkOS JWKS and check `iss`, `aud`, `exp`. Cache the JWKS.
- Dynamic Client Registration must be enabled in WorkOS so Claude can register itself as a client – document what I need to configure in the WorkOS dashboard.
- Optional: only allow my own email or user ID (allowlist via environment variable).
- The REST API and the web UI may run without auth at first, read-only; make this switchable via configuration. If I later protect them, propose the simplest option that works with the web UI (e.g. a WorkOS AuthKit login with a session cookie) – the MCP token flow stays separate.

All secrets and domains as environment variables, e.g. `PUBLIC_BASE_URL`, `WORKOS_AUTHKIT_DOMAIN`, `WORKOS_CLIENT_ID`, `ALLOWED_USERS`. No secrets in the repo.

### Phase 9 – Tests

- Parser tests using **saved sample responses** per source under `src/test/resources/fixtures/` (no live requests in unit tests).
- Tests for date validation (a stale page is detected), version normalization, the horror filter, and the time window with lead time.
- Ktor `testApplication` tests for REST and for the 401/metadata flow of the MCP endpoint.
- A test that the web UI's static files are served at `/` and that every query parameter the UI uses is accepted by the REST API.
- A manual smoke script that fetches all sources live once and prints a summary.

### Phase 10 – Deployment to Railway

- A multi-stage **Dockerfile** (Gradle build, slim JRE 21 image); the server listens on `PORT` from the environment.
- `railway.json` or a short guide in the README: variables, health check on `/health`, domain.
- A README covering: architecture overview, local startup, environment variables, WorkOS setup, how to open the web UI, and how to add the MCP server to Claude as a custom connector.

## Quality criteria

- Honestly report "stale" or "unreachable" rather than returning old or guessed times.
- Each adapter is individually testable and replaceable; if one source fails, the others keep delivering.
- Respect robots.txt and terms of use, keep request frequency moderate, personal use only.
- Clean, idiomatic Kotlin with short explanations at instructive spots.

Start with **phase 0** and show me `docs/sources.md` before writing any code.
