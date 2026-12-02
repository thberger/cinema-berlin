# Cinema Berlin

A Kotlin + Ktor service that collects today's showtimes from Berlin cinemas and serves them as a REST API, a small web UI and a remote MCP server for Claude.
The full brief is in [`kino-berlin-startprompt-en.md`](kino-berlin-startprompt-en.md), and the source research is in [`docs/sources.md`](docs/sources.md).

**Status:** all ten phases of the brief are built. The service fetches all five sources several times a day (06, 10, 14, 18 and 22 o'clock in Berlin), keeps the merged program for today and tomorrow (in memory, and on disk if it has a data folder), and serves it as a JSON API under `/api`, as a web page at `/` and as a remote MCP server at `/mcp`, protected with OAuth 2.1 via WorkOS AuthKit. It deploys to Railway from the `Dockerfile`. The page and the REST API need a WorkOS sign-in once `WORKOS_CLIENT_ID` is set, or a shared password with `WEB_PASSWORD`; with neither they are open.

## Architecture

```mermaid
flowchart LR
    subgraph sites["Cinema sites"]
        yorck["yorck.de"]
        cinestar["cinestar.de"]
        uci["uci-kinowelt.de"]
        cinemaxx["cinemaxx.de"]
        berlinde["berlin.de/kino"]
    end
    sites -->|"polite HTTP client:<br/>rate limit, retries, robots rules"| adapters["Adapters<br/>one per source"]
    adapters --> refresher["Refresher<br/>chains and berlin.de in parallel,<br/>then berlin.de as fallback"]
    refresher --> snapshot[("Snapshot in memory<br/>today and tomorrow")]
    snapshot --> search["ShowtimeSearch<br/>window, area, film,<br/>versions, genre filter"]
    search --> rest["REST API<br/>/api/..."]
    rest --> ui["Web UI<br/>/"]
    search --> mcp["MCP server<br/>/mcp"]
    workos["WorkOS AuthKit"] -. "signs tokens" .-> mcp
    claude["Claude"] -->|"OAuth 2.1,<br/>Streamable HTTP"| mcp
```

- **Fetching** (`sources`, `service`): a refresh runs at startup (unless the saved data is current), at fixed times of the day and on demand. Each adapter returns, per cinema and date, whether its data is *current*, *not yet published*, *stale* or *unreachable*, checked against the requested date. Per cinema, the chain's own site wins, berlin.de is the fallback. The result replaces the previous snapshot; only a cinema that no source covers any more for a day keeps its earlier showtimes, marked with their load time.
- **Searching** (`service`): one query model (`ShowtimeQuery`) serves all three interfaces, so the web UI, the REST API and Claude get the same rules and the same answers, including what is missing.
- **Interfaces** (`api`, `mcp`, `auth`): the REST API and the page are read-only and open; `/mcp` is an OAuth resource server for tokens from WorkOS AuthKit.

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

Then open http://localhost:8080/ for the web UI (on Railway: `https://<domain>/`). Run the tests with `./gradlew test`.

For work on the UI or the MCP tools, run the app with made-up showtimes instead of the cinema sites, so restarts cost the sources nothing:

```bash
./gradlew runDemo
```

With `WEB_PASSWORD=…` in front, the demo has the login too. The demo data covers every state the page shows: horror that is filtered out, films with an unclear genre, a berlin.de fallback, a cinema without current data, and the "no data yet" state in the first 3 seconds after a start. It lives in the test sources (`src/test/kotlin/berlin/cinema/dev/DemoServer.kt`) and never ships.

## Configuration (environment variables)

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | `8080` | HTTP port (Railway sets it) |
| `PUBLIC_BASE_URL` | `http://localhost:$PORT` | Public URL of the service, without a trailing slash |
| `LOG_FORMAT` | `plain` | `plain` for readable lines, `json` for structured logs (one JSON object per line) |
| `SOURCE_CONTACT` | none | How cinema sites can reach you (e-mail address or URL). It goes into the User-Agent; set it in production. Without it, the service logs a warning |
| `REFRESH_AT` | `06:00,10:00,14:00,18:00,22:00` | Berlin wall-clock times of the planned refreshes, comma-separated |
| `REFRESH_USERS` | none | WorkOS user IDs (`user_…`) or verified e-mails, comma-separated, of those who may start a refresh on the page ("Jetzt aktualisieren"). Nobody unless set |
| `REFRESH_COOLDOWN_MINUTES` | `15` | On-demand refreshes within this time after the last one are ignored |
| `REFRESH_ON_STARTUP` | `true` | Fetch right after startup (the cache is in memory). Set it to `false` while developing, to spare the sources on every restart |

| `WORKOS_CLIENT_ID` | none | The WorkOS client ID (`client_…`). When set, the page and the REST API need a personal WorkOS sign-in. Needs `SESSION_SECRET` and `ALLOWED_USERS` |
| `SESSION_SECRET` | none | **Secret.** At least 32 random characters (`openssl rand -hex 32`); encrypts and signs the login cookie. Changing it logs everyone out |
| `WEB_PASSWORD` | none | **Secret.** One shared password (at least 12 characters) for the page and the REST API. Only used while `WORKOS_CLIENT_ID` is not set |
| `DATA_DIR` | Railway's volume, otherwise none | Folder in which the showtimes are saved, so they survive a restart. Without it they are kept in memory only |
| `MCP_AUTH` | `workos` | `workos`: `/mcp` needs a WorkOS AuthKit token (see below). `none`: `/mcp` is open, for local development only |
| `WORKOS_AUTHKIT_DOMAIN` | none | The AuthKit domain from the WorkOS dashboard, e.g. `youthful-ginger-43.authkit.app`. Without it (and without `MCP_AUTH=none`), `/mcp` is switched off and answers `503`, never open by accident |
| `ALLOWED_USERS` | none | Required with `WORKOS_CLIENT_ID` or `WORKOS_AUTHKIT_DOMAIN`. Who may use the page, the REST API and `/mcp`: WorkOS user IDs (`user_…`) and e-mail addresses, comma-separated, or `*` for everyone who can sign in. The service doesn't start without it, because anyone who can create an AuthKit account gets a valid token |

Apart from `SESSION_SECRET` and `WEB_PASSWORD`, none of these are secrets. The service needs no WorkOS API key: it only checks tokens against AuthKit's public keys.

## Deploy to Railway

Railway builds the `Dockerfile` in the repository root: a Gradle build on JDK 21, then an image with only a JRE 21 and the jars, running as an unprivileged user. The app listens on Railway's `PORT`. There is no `railway.json`: Railway's config-as-code file is deprecated for new services, and the few settings below live in the dashboard.

### First deploy, in this order

The public domain comes first, because `PUBLIC_BASE_URL`, the WorkOS Resource Indicator and the URL in Claude all derive from it and must match exactly.

1. **Service:** *New Project → Deploy from GitHub repo* → this repository. The first deploy already runs: without variables, `/mcp` is simply off.
2. **Domain:** *Settings → Networking → Generate Domain*, e.g. `cinema-berlin-production.up.railway.app`.
3. **Health check:** *Settings → Deploy → Healthcheck Path* `/health`. It answers as soon as the server is up; the first fetch of the sources runs in the background.
4. **Variables** (*Variables* tab):
   - `PUBLIC_BASE_URL` = `https://<domain>` (no trailing slash)
   - `SOURCE_CONTACT` = how the cinema sites can reach you (e-mail or URL)
   - `WORKOS_AUTHKIT_DOMAIN` = your AuthKit domain
   - `WORKOS_CLIENT_ID` = the client ID (`client_…`) of the same WorkOS environment
   - `SESSION_SECRET` = the output of `openssl rand -hex 32`
   - `ALLOWED_USERS` = `*` for everyone who signs up, or a comma-separated list of e-mails and `user_…` IDs. With `*` the showtimes are effectively public, although the cinemas' sites allow personal use only.
   - `WEB_PASSWORD` = a long password, if the service should be locked before WorkOS is set up. It stops counting once `WORKOS_CLIENT_ID` is set.
   - `PORT` comes from Railway; `LOG_FORMAT` is already `json` in the image.
5. **WorkOS:** add the Resource Indicator `https://<domain>/mcp` and turn on CIMD ([WorkOS setup](#workos-setup-dashboard)).
6. **Claude:** add the connector `https://<domain>/mcp` ([Add to Claude](#add-to-claude)).
7. **Check:** `https://<domain>/` is the web UI. About six minutes after a deploy, when the first fetch is done, `https://<domain>/api/sources/status` shows every source.

### Good to know

- **Attach a volume, so a restart keeps the showtimes.** Right-click the service on the project canvas, *Attach volume*, mount path `/data`; or `railway volume add --mount-path /data`. Railway tells the service where it is. The container starts as root only to hand the folder to the user `app`, and the app itself runs as `app`.
  - After a restart the service uses the saved showtimes and fetches nothing, if they are from the latest planned run or newer.
  - Without a volume, every deploy or restart fetches every source again (about 230 requests, six minutes). In the evening that can lose the rest of the day: on Wednesday 2026-12-02, berlin.de had already dropped the current day.
  - A volume is billed by the space used (here well under 1 MB), and a redeploy has a few seconds of downtime.
- **Watch paths:** set *Settings → Source → Watch Paths* to `src/main/**`, `build.gradle.kts`, `settings.gradle.kts`, `gradle/**`, `docker-entrypoint.sh` and `Dockerfile`, so that changes to the README, docs or tests don't redeploy.
- **One replica.** Each instance would fetch the sources on its own and keep its own snapshot and cooldown.
- **Memory:** the JVM uses 75 % of the container's limit as heap; 512 MB is enough. An `OutOfMemoryError` ends the process, and the default restart policy (*On Failure*) starts it again.
- **Logs** are JSON lines with the request ID (`callId`) of each request.

Try the image locally (needs Docker):

```bash
docker build -t cinema-berlin .
```

```bash
docker run --rm -p 8080:8080 -e REFRESH_ON_STARTUP=false cinema-berlin
```

## Web UI

A single page at `/`: plain HTML, CSS and JavaScript in [`src/main/resources/web/`](src/main/resources/web/), no build step and no framework. Vanilla JavaScript rather than htmx, because the API returns JSON and the brief rules out rendering showtimes on the server; htmx would need a client-side template layer on top.

- **Data:** only from the REST API (`/api/showtimes`, `/api/cinemas`). The page has no other data path.
- **Filters in the URL:** the page's query parameters are exactly those of `GET /api/showtimes`, so a bookmark is a saved search, e.g. `/?lead=15&area=inside_ring&versions=OmU,OmeU,OV`. A test checks that the page uses no parameter the API doesn't know.
- **Layout:** showtimes in half-hour blocks with sticky headings; each row has time, film (linked to the source's page), cinema and Ortsteil, a version badge, and markers for 3D, an unclear genre and a berlin.de fallback. The header says when the data was loaded, and whether new data is being loaded. Next to the number of showings is the number of cinemas without data, linked to the footer, which groups them by reason (e.g. "berlin.de zeigt diesen Tag nicht mehr an"). The footer also lists sources with problems, and the excluded and unclear titles with their reasons.
- **Phone first:** readable at 375 px without horizontal scrolling, 44 px tap targets, 16 px inputs (no zoom on iOS). Light and dark follow `prefers-color-scheme`.
- **States:** "no data yet" after a start (retries by itself), API unreachable, a bad filter in a bookmark (with a reset), and no showings in the window.
- **Fresh:** reloads every two minutes and when the page comes back into view, so started showings drop out.
- **Nothing external:** no CDN, font service or tracker. A strict Content Security Policy makes the browser enforce that. Text answers are gzipped (a whole day shrinks from about 190 KB).

## MCP server

A remote MCP server at `/mcp` over Streamable HTTP, built with the official Kotlin SDK (0.16.0). It is **stateless**: every POST gets a fresh server session that is closed after the answer, so restarts can't break a client's session. GET and DELETE answer `405`. DNS-rebinding protection lets through only requests whose `Host` is localhost or the host of `PUBLIC_BASE_URL`.

| Tool | What for | Arguments |
|---|---|---|
| `list_showtimes` | "What's on tonight inside the ring after 20:00 in OV?" | The parameters of `GET /api/showtimes` (`date`, `from`, `until`, `lead`, `area`, `film`, `versions`, `excludeGenres`), plus `limit` (default 100) |
| `where_is_film_playing` | "Where is Hamnet playing today from 8 pm?" | `film` (required), `date`, `from`, `until` (default end of the day), `lead`, `area`, `versions`; no genre filter |
| `list_cinemas` | Which cinemas are covered, valid area names | `area` |
| `source_status` | How current the data is | none |

The two search tools use the REST API's parameter names and its parser, so the rules and the error messages are the same. Answers are compact text, one line per showing, followed by the films left out by the genre filter, the films with an unclear genre, and the cinemas without current data. Bad arguments come back as tool errors that say what would have worked. The server's `instructions` explain versions, Berlin time and the genre filter to the model.

Try it locally with the demo data (`./gradlew runDemo`):

```bash
curl -s http://localhost:8080/mcp -H "Content-Type: application/json" -H "Accept: application/json, text/event-stream" -d '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"list_showtimes","arguments":{"area":"inside_ring","until":"23:00"}}}'
```

### Authentication (OAuth 2.1 with WorkOS AuthKit)

`/mcp` is an OAuth resource server as the MCP authorization spec describes; WorkOS AuthKit is the authorization server that signs users in and issues the tokens.

- `/.well-known/oauth-protected-resource/mcp` (also at the root path) is the Protected Resource Metadata (RFC 9728): the resource `<PUBLIC_BASE_URL>/mcp` and AuthKit as its authorization server.
- A request without a valid token gets `401` with `WWW-Authenticate: Bearer resource_metadata="…"`. That is how Claude finds out where to sign in.
- A token counts only if AuthKit's published keys (JWKS, cached for a day) verify its signature, `iss` is the AuthKit domain, `aud` is exactly `<PUBLIC_BASE_URL>/mcp`, it hasn't expired, and it isn't one of WorkOS's AI-agent tokens. Anything else is `401` with `error="invalid_token"`.
- A valid token of someone not in `ALLOWED_USERS` gets `403`, which Claude treats as final instead of asking to sign in again. The log names the refused user ID.

### WorkOS setup (dashboard)

1. Pick an environment (Staging is free) and copy the **AuthKit domain** from *Domains* into `WORKOS_AUTHKIT_DOMAIN`.
2. *Connect → Configuration*: turn on **Client ID Metadata Document** (Claude registers itself this way) and, for older clients, **Dynamic Client Registration**.
3. Add a **Resource Indicator** `<PUBLIC_BASE_URL>/mcp`, e.g. `https://cinema.up.railway.app/mcp`, and *Set as default*. It must be exactly the URL you give Claude: AuthKit puts it into the tokens' `aud`, and the service accepts no other.
4. Decide who may sign in, and set `ALLOWED_USERS`:
   - **User ID:** sign in once (step "Add to Claude" below). The service answers `403` and logs `"/mcp refused for user_…"`; put that ID into `ALLOWED_USERS` and restart. The ID is also under *Users* in the dashboard.
   - **E-mail:** under *Authentication → Features → JWT Template*, add `{"email": {{ user.email }}}`, then list your e-mail address.
5. Check AuthKit's metadata: `curl https://<AUTHKIT_DOMAIN>/.well-known/oauth-authorization-server` should show `"client_id_metadata_document_supported": true` and `"none"` among the token endpoint auth methods. Claude only uses CIMD with both; otherwise it falls back to Dynamic Client Registration.

### Add to Claude

- **claude.ai, Desktop and mobile:** *Settings → Connectors → Add custom connector*, name it, URL `<PUBLIC_BASE_URL>/mcp`. Claude finds AuthKit through the `401`, opens its sign-in page, and connects. Its callback is `https://claude.ai/api/mcp/auth_callback`; with CIMD nothing needs registering in WorkOS.
- **Claude Code:** `claude mcp add --transport http kino-berlin <PUBLIC_BASE_URL>/mcp`, then sign in from `/mcp` in Claude Code.

### The page and the REST API

They have their own sign-in, separate from the tokens of `/mcp`:

1. `/login` shows a button. `/auth/start` sends the browser to WorkOS, with a random `state` and the hash of a random PKCE verifier; both are kept in an encrypted cookie for ten minutes.
2. WorkOS signs the user in (or up) and sends the browser back to `/auth/callback` with a code. The `state` must be the one this browser started with, and it works once.
3. The service redeems the code with the verifier, so it needs no WorkOS API key. An e-mail address only counts if WorkOS has verified it.
4. Whoever `ALLOWED_USERS` lets in gets an encrypted, HttpOnly session cookie for seven days. The list is checked on every request.

`/logout` ends the session here and at WorkOS. The static files stay public: the login page needs them, and they hold no data.

In the WorkOS dashboard this needs, under *Applications → your app → Redirects*: the redirect URI `<PUBLIC_BASE_URL>/auth/callback` and the sign-out URI `<PUBLIC_BASE_URL>/login`.

## REST API

All responses are JSON and carry `Cache-Control: no-store`, because every answer depends on the current time. Berlin wall-clock times are ISO local date-times (`2026-11-29T19:30`), points in time are UTC instants (`2026-11-29T13:17:42Z`).

| Endpoint | Answer |
|---|---|
| `GET /api/showtimes?…` | The showings in the window, chronological, plus the applied query, excluded and unclear titles, cinemas without current data (`gaps`), days the service doesn't hold, and the state of every source. `503` with `Retry-After` until the first refresh after a start is done; `400` with the parameter's name for a bad value or an unknown parameter |
| `GET /api/cinemas` | The 48 cinemas, and the Bezirke with their Ortsteile for the area filter |
| `GET /api/sources/status` | Per source: state (`current`, `partial`, `stale`, `unreachable`), last fetch, last success, counts, problems and warnings. Also whether a refresh is running, the last one, and the next planned one |
| `POST /api/refresh` | Starts a refresh, for those who may (otherwise `403`): `202` `started` or `already_running`; `429` `cooling_down` with `Retry-After` within 15 min of the last one |

A cinema is in `gaps` when neither its chain's site nor berlin.de reliably covers the day. There is no age limit: "stale" means the answer doesn't cover that day, not that it is old. Each problem has a `kind` and, if known, a `cause` (`day_dropped`, `ends_earlier`, `no_program`, `page_removed`, `bot_check`). A cinema that is closed that day is not a gap.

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

## How fetching works

- **When:** at 06, 10, 14, 18 and 22 o'clock Berlin time, at startup unless the saved data is current, and by hand (`REFRESH_USERS`, with a cooldown). Each refresh fetches today and tomorrow. It replaces the previous result, except where a cinema would otherwise have no data for a day: sites stop listing a day before it is over, so its earlier showtimes stay, marked with their load time.
- **What:** the four chain sources and berlin.de at the same time, then berlin.de again only for chain cinemas whose chain had no current data. A cold start makes about 230 requests and takes about 6 minutes, because it also loads film details for the genres (up to 150 berlin.de film pages). Later refreshes make about 40.
- **Politely:** one shared HTTP client with an identifying User-Agent, at least 1 s between two requests to the same host (2 s for berlin.de), retries with backoff for 5xx, 429 and network errors, timeouts, and gzip. Booking hosts and robots.txt-disallowed paths are blocked in the client, redirects included. There is no HTTP cache, deliberately (see [`docs/sources.md`](docs/sources.md) §8).

## Tests

`./gradlew test` runs the whole suite (about 370 tests, under a minute). No test touches the network: the adapters read saved responses from `src/test/resources/fixtures/<source>/`, the refresh runs on fake sources, and the OAuth tests sign tokens with a key made at test time.

| What | Where |
|---|---|
| Parsers on saved responses, per source | `sources/<source>/*ParserTest`, `*AdapterTest`, `service/AllSourcesFixtureTest` |
| Stale data detected, per source | e.g. `BerlinDeAdapterTest` (no program block, program ends early, past date), `YorckCoverageTest`, `UciCoverageTest`, `CineStarParserTest`, `CinemaxxAdapterTest` |
| Version normalisation | `domain/VersionTest` and one versions test per source |
| Horror filter, time window and lead time | `service/GenreFilterTest`, `ShowtimeQueryTest`, `ShowtimeSearchTest` |
| Polite HTTP client (rate limit, retries, robots rules, body limit) | `sources/PoliteHttpClientTest` |
| REST API, including gaps, missing days and reason codes in JSON | `api/ApiRoutesTest`, `ApiNotesTest`, `ShowtimeParamsTest` |
| Web UI served at `/`; every parameter *and every value* the page sends is accepted by the API | `api/WebUiTest` |
| MCP with the SDK's own client; the tools' text | `mcp/McpEndpointTest`, `CinemaToolsTest` |
| OAuth: 401 and metadata, token checks, allowlist and 403 | `auth/McpAuthTest` |
| The production wiring starts without network access | `ProductionWiringTest` |

**Coverage:** `./gradlew koverHtmlReport` writes `build/reports/kover/html/index.html`. At Phase 9: 98 % of lines. What isn't covered is mostly generated serializer code and the production entry points that only run live.

**Smoke check (manual, live):** fetches every source once, as a refresh does, and prints a summary per source and per day. Exit code 1 if a source is stale or unreachable.

```bash
./gradlew smoke
```

That fetches only the program pages, about 40 requests. `./gradlew smoke --args=--details` also fetches the film pages that supply genres (up to about 250 requests), so use it sparingly. Set `SOURCE_CONTACT` as for the service.

## Package layout (`src/main/kotlin/berlin/cinema/`)

Cinema master data lives in [`src/main/resources/cinemas.yaml`](src/main/resources/cinemas.yaml) (48 cinemas), the genre filter's hand corrections in [`genre-rules.yaml`](src/main/resources/genre-rules.yaml), the web UI in [`src/main/resources/web/`](src/main/resources/web/). Test fixtures (saved source responses) live in `src/test/resources/fixtures/<source>/`.

| Package | Content | Phase |
|---|---|---|
| `config` | `AppConfig` (environment variables) with `McpAuthConfig`, `CinemaCatalogLoader` (`cinemas.yaml`), `GenreRulesLoader` (`genre-rules.yaml`) | 1, 2, 4, 8 |
| `api` | HTTP routes (`/health`, `/api/...`), query parameter parsing, the JSON shapes (DTOs), JSON setup, the web UI route and compression | 1, 5, 6 |
| `domain` | `Cinema`, `Showtime`, `Version`/`VersionKind`, `SourceResult`/`CinemaOutcome`, `CinemaCatalog` | 2, 4 |
| `sources` | `SourceAdapter` contract, the polite HTTP client (rate limit, retries, robots rules), plus one package per source: `yorck`, `cinestar`, `uci`, `cinemaxx`, `berlinde` | 2–3 |
| `service` | `mergeSources` (chain first, berlin.de fallback), `Refresher` (fetch plan), `RefreshService` (snapshot, cooldown), daily schedule, `ShowtimeSearch` (query, time window, area, film search, genre filter) | 2–4 |
| `mcp` | MCP endpoint (stateless Streamable HTTP, DNS-rebinding protection) and the four tools with their text answers | 7 |
| `auth` | `/mcp` as an OAuth resource server (token check against AuthKit's JWKS, `401` challenge, resource metadata, allowlist); the sign-in for the page and the REST API (WorkOS or a shared password) | 8 |
