# Sources – Phase 0 findings

Researched **Sat 2026-11-28, 22:35–23:00 Europe/Berlin**. All requests used plain HTTP with an identifying User-Agent, ≤ 1 req/s per host (berlin.de: ≥ 2 s). robots.txt was read before anything else.
Detailed per-source notes, with curl examples, field tables and pitfalls, are in [`docs/research/`](research/). Raw, untrimmed responses (future test fixtures) are in `research/samples/<source>/`.

## 1. Verdict at a glance

| Source | Verdict | How the data gets into the page | Adapter endpoint | Requests / refresh | Covers |
|---|---|---|---|---|---|
| **yorck.de** | ✅ usable | Next.js SSG: **embedded JSON** in `__NEXT_DATA__` (Contentful ← Vista) | `GET https://www.yorck.de/filme` → parse `__NEXT_DATA__` | **1** (+ cached film details for secondary genres) | all 14 Yorck cinemas |
| **cinestar.de** | ✅ usable | **JSON API** loaded by the React frontend | `GET https://www.cinestar.de/api/cinema/{3\|9}/show/?appVersion=1.6.0` | **2** | Cubix (3), KulturBrauerei (9) |
| **uci-kinowelt.de** | ✅ usable (HTML) | **Server-rendered HTML** with `data-*` attributes per performance; no schedule JSON exists | `GET https://www.uci-kinowelt.de/kinoprogramm/berlin-east-side-gallery/82/list` | **1** | UCI Luxe Mercedes Platz (82) |
| **cinemaxx.de** | ✅ usable | **JSON API** (Vista "microservices" via the site's Next.js proxy), anonymous guest token as cookies | `POST /api/microservice/auth/token`, then `GET /api/microservice/showings/cinemas/1107/films?showingDate=YYYY-MM-DD&minEmbargoLevel=3&includesSession=true&includeSessionAttributes=true` | **3** (token reusable 12 h → 2) | CinemaxX Potsdamer Platz (1107) |
| **berlin.de/kino** | ✅ usable as fallback (HTML) | **Static HTML**, one page per cinema, all listed days on it; no feed/JSON | `GET https://www.berlin.de/kino/_bin/kinodetail.php/<ID>` | **~30** (one per berlin.de-only cinema) | everything without a chain source |

**Excluded / never fetched**

| What | Why |
|---|---|
| filmstarts.de, kino.de, zoopalast-berlin.de | Known from the kickoff prompt as blocked or disallowed by robots.txt. Not re-checked. Zoo Palast is covered by berlin.de. |
| `berlin.de/kino/_bin/trefferliste.php` (per-date search), `berlin.de/stadtplan` | `Disallow` for `User-agent: *` |
| Booking hosts: `webticketing3.cinestar.de`, `buchung.uci-kinowelt.de`, `cinemaxx.de/buchtickets/` | `Disallow: /` (CineStar), Cloudflare challenge (UCI), `Disallow: /buchtickets/` (CinemaxX). Used **only as outbound links**. |
| Yorck's internal ticketing APIs (AWS `execute-api`) and the Contentful token embedded in its JS | Technically reachable, but not a published API → deliberately not used. |

## 2. robots.txt and terms of use

| Source | robots.txt (relevant paths) | Terms |
|---|---|---|
| yorck.de | `Allow: /` for all | Impressum: website "zum persönlichen Gebrauch", content protected by copyright. No scraping clause. |
| cinestar.de | `/api/` allowed (only `/app.php`, `/app_dev.php`, `/admin` disallowed) | Personal use, copyright. No scraping clause. |
| uci-kinowelt.de | Everything allowed | Non-commercial personal use only. Re-publishing needs written permission. No scraping clause. |
| cinemaxx.de | `/api/`, `/kinoprogramm/` allowed; `/buchtickets/`, `/order/`, `/mein-konto` disallowed | Impressum: content protected by copyright. AGB has no scraping clause. |
| berlin.de | `kinodetail.php`, `filmdetail.php`, `azkino.php` allowed | The robots.txt header requires a **clearly identifying UA** and full REP compliance. The Impressum protects the collection of content. |

**Consequences for the service:** personal use only. Store **facts only** (title, time, cinema, version, genre, links), and never posters, synopses or trailers. Link back to the source. Keep the request rate low. The UA has to identify the service and give a contact, configured via env var. It must not hard-code a personal address in the repo.

## 3. Freshness – the three findings that shape the design

**(a) Chain sources drop shows that have already started; berlin.de keeps them.**

| Source | Today's shows in the response | Upstream cache age observed |
|---|---|---|
| Yorck | only sessions starting after page generation (regenerated every ~10–15 min) | ≤ ~10–15 min |
| CineStar | started shows removed | `s-maxage=600`. With `appVersion` the age was 28–63 s; without it a copy was 18 min old. |
| UCI | started shows removed at render time | CDN `max-age=900` (15 min) |
| CinemaxX | removed ~8–11 min after start | `max-age=60`, but an `age: 629` copy was seen |
| berlin.de | **all of today's shows, including past ones** (e.g. Cubix: 45 vs. CineStar's 5 remaining at 22:38) | `s-maxage=120` |

The main use case ("from now + lead time") is unaffected. But a near-empty *today* late in the evening is **normal for chain sources** and must not be reported as stale. Snapshots are not merged (decision §9.2); each fetch replaces the previous one. Session IDs (`sessionId`, `perf_id`, `systemId`, Yorck `sys.id`) are still useful as deduplication keys within one fetch.

**(b) Every source has the full program only up to the end of the film week (Thursday–Wednesday).**
Tonight all five sources run through **Wed 02.12**. After that there are only events and presales (up to mid-2027). CineStar says new weeks are published on **Tuesday**. For the others this is unverified. So on Wednesday, "tomorrow" (Thursday) may legitimately be missing, which means **not yet published**. That is not the same as stale. → Re-check on a Tuesday or Wednesday (open item §8).

**(c) berlin.de was *not* stale tonight.** Cubix and KulturBrauerei, the cinemas the kickoff prompt flags as known offenders, were current. Cubix matched the CineStar API exactly for 29.11.–02.12. Chain-first is still right, because chain sources have better version flags, genres and stable IDs. But "stale" must be decided **per fetch from the data**, never assumed per source.

## 4. Date/time formats and stale detection

| Source | Start time format | Requested date "really present" check | "Not published yet" vs. stale |
|---|---|---|---|
| Yorck | `2026-11-29T11:00:00+01:00` (ISO with offset) | ≥ 1 session on tomorrow for most cinemas; max session date ≥ tomorrow; snapshot age (`Date − Age`) < ~1 h | Tomorrow's sessions absent while the week horizon < tomorrow → not published |
| CineStar | `"2026-11-29 19:40 CET"` (local + zone **abbreviation**) | every showtime `cinema` == requested ID; ≥ ~5 `movie` showtimes on tomorrow; latest regular date ≥ coming Wednesday | as Yorck |
| UCI | `data-date="20261129"` + `data-time="16:45"` (local, no offset) | `meta uci:cinemaId` == 82; `#fp-datum-0` == today / "Heute", `#fp-datum-1` == tomorrow; ≥ 1 performance on tomorrow | as Yorck |
| CinemaxX | `showTimeWithTimeZone` `2026-11-29T12:10:00+01:00`; **after-midnight shows sit in the previous day's group** (`isMidnightSession` is false) | `responseCode == 0`; every group date == requested date; calendar day taken from `showTimeWithTimeZone` | `result: []` for a date → not published (seen for 03.12.) |
| berlin.de | `Sa, 28.11.26` + `20:00 (OmU)` (2-digit year, German weekday) | page has a "Filme im …" block; dates ≥ target present; weekday matches date | global horizon = last `#kino_datum` option; target > horizon → not published. Target missing but later dates present → **closed that day** |

→ The `sealed` source result from Phase 2 needs at least: `Fresh`, `NotYetPublished`, `Stale(reason)`, `Unreachable(cause)`, plus partial success per cinema. HTTP 410 on berlin.de → cinema removed.

## 5. Version normalisation – raw tokens seen tonight

| Canonical | Yorck `formats[]` | CineStar showtime `attributes[]` | UCI `data-version` (set, `\|`-separated, unordered) | CinemaxX session `attributes[].value` | berlin.de time suffix |
|---|---|---|---|---|---|
| **DF** (German) | `DF` | `LANG_DE` without `AUDIO_*`/`OV` | no language token | `german` | none |
| **OmU** | `OmU` | `AUDIO_OmU` | `omu` | `om-u` | `(OmU)` |
| **OmeU** | `OmeU` | `AUDIO_OmeU` | `omeu` | `englische-untertitel` + original language (`telugu`, `tamil`, …) | `(OmenglU)` |
| **OV** | `OV` | `AUDIO_OV` | `ov` | `english` without subtitles | `(OV)` |
| DF with English subtitles | – | – | – | – | `(DFmEnglU)` (title sometimes `DFmenglU`) |
| foreign-language dub | – | `OV` + `LANG_UK` without `AUDIO_*` → **Ukrainian dub**, *not* OV | – | – | – |
| **3D flag** | `3D` | `3D` | `3d` | `3d` | part of the title, own film ID (`Wie verhext 3D`) |

Other tags to tolerate (map to flags or ignore): Yorck `KF`, `SV`, `Sneak`, `Festival`, `Lesung`, series tags (`Creepy C`, `Mongay`, `InTheMood`). CineStar `ET_*`, `ZGP_*`, `FSK_*`, `Flmzlg*`. UCI `imax`, `isens`, `screenx`, numeric codes (map via the page legend). CinemaxX `epic`, `atmos`, `hdr`, `premiere`, `sneak-preview`.
Not seen anywhere tonight: `engl. OF`, `OmdeU`, `70mm`.

**Known traps:**
- A session can carry **two** language tags (Yorck `OmU,DF`; CinemaxX `german`+`om-u` on *Ramayana*). Keep the raw value and flag it.
- CineStar event and festival tags are unreliable (the "AROUND THE WORLD" festival is tagged only `LANG_DE`). Treat the version as **unknown**.
- Sneak previews are pseudo-films (Yorck `Sneak`, CineStar `CineSneak`, UCI "Überraschungspremiere", CinemaxX "Sneak"/"Sneak OV"). Their title is meaningless.

## 6. Genres (for the horror filter)

| Source | Where | Primary / secondary |
|---|---|---|
| Yorck | listing: `mainLabel` (primary only). Film detail `/_next/data/<buildId>/de/filme/<slug>.json`: `additionalLabels[]` | both, but secondary needs 1 cached request per film (~46 films on 28/29.11.) |
| CineStar | `genres[]` (all), `subtitle` = primary | both, in the main response |
| UCI | 3rd `li` of `ul.film-info`, comma-separated (`Horrorfilm, Thriller, Science-Fiction`) | both, in the main response |
| CinemaxX | `genres[]` (mixed DE/EN, no primary marker) | all, in the main response |
| berlin.de | **film page only**, **exactly one** genre | primary only; ~200–300 film IDs in total → cache per film ID for weeks |

Match genres case-insensitively by substring (`horror`, so `Horrorfilm` also matches). berlin.de-only films are where the **override list** (title → always or never exclude) and the "unclear" flag matter most. Optionally enrich berlin.de films with genres from a chain source that shows the same title (normalised title match).

**Implemented in Phase 4** (`service/GenreFilter.kt`, rules in `src/main/resources/genre-rules.yaml`): the genres of a title are the union over all sources and days of the snapshot, keyed by the normalised title without a trailing year. A berlin.de film that a chain also shows therefore gets the chain's secondary genres. Unclear cases stay in the result with a reason: no genre from any source, the title mentions the term, or berlin.de's single genre is a related one (`thriller`, `mystery`).

## 7. Cinema master data and deduplication

- Master data: [`docs/research/cinemas.draft.yaml`](research/cinemas.draft.yaml) (table and notes in [`cinemas-masterdata.md`](research/cinemas-masterdata.md)). **48 cinemas: 41 inside the ring, 7 outside.** All berlin.de IDs are verified. The previously unknown IDs are **Babylon Kreuzberg 30158** and **Capitol Dahlem 30168**. The seven extra cinemas inside the ring (Cineplex Neukölln, Zeughauskino, Il Kino, Filmrauschpalast, Planetarium, Königstadt, Z-inema) were added at the owner's request.
- The ring classification was checked against the OpenStreetMap Ringbahn geometry and has no conflicts. Borderline cases are Cosima (89 m outside), Planetarium (86 m inside), Bundesplatz-Kino (141 m inside), Arsenal (146 m outside) and Odeon (323 m inside).
- **Chain IDs** (now filled into the YAML):

| Chain | ID used by the adapter | Cinemas |
|---|---|---|
| Yorck | Vista cinema ID = prefix of the session ID | delphi LUX 1001, Babylon Kreuzberg 1002, Rollberg 1003, Yorck 1004, Capitol Dahlem 1005, Neues Off 1006, Passage 1007, Odeon 1008, International 1009, Filmtheater am Friedrichshain 1010, Blauer Stern 1011, Cinema Paris 1012, Delphi Filmpalast 1013, Kant Kino 1019 |
| CineStar | `/api/cinema/{id}` | Cubix 3, KulturBrauerei 9 (also in Berlin: Tegel 5, Hellersdorf 6) |
| UCI | `site_id` | Luxe Mercedes Platz (site name "East Side Gallery \| Luxe") 82 (also in Berlin: Gropius Passagen 43, Am Eastgate 44) |
| CinemaxX | `cinemaId` | Potsdamer Platz ("Berlin") 1107, the only one in Berlin |

- **Match cinemas by ID, never by name.** Names have trailing spaces (`"Blauer Stern "`) and are ambiguous ("Babylon" on berlin.de is Babylon Mitte, while "Capitol" 1011 is in Königs Wusterhausen). berlin.de district labels and coordinates are sometimes wrong (e.g. Lichtblick is labelled "Mitte"), so district and ring always come from our master data.
- **Precedence per (cinema, date):** use the chain source if its result is `Fresh`. Otherwise fall back to berlin.de, if fresh, and say so in the response (`source: berlin.de (fallback)`). That costs at most 18 extra berlin.de requests, and only when a chain source fails.

## 8. Recommended fetch plan and HTTP client rules

**Per full refresh (today + tomorrow; once a day at 14:00 plus on demand, see §9.1):** Yorck 1 + CineStar 2 + UCI 1 + CinemaxX 2–3 + berlin.de ~30 = **~37 requests**, spread over 5 hosts. A cold start adds detail requests: Yorck genres ~46, berlin.de film pages ~130 (only the films of today and tomorrow; 126 in the first live run), all in one run (≤ 150 per run). After that only a few new films per week are added.

HTTP client rules (all learned from tonight's responses):
- Use **one rate limiter per host** (≥ 1 s; 2 s for berlin.de is polite and still fast enough). Send requests sequentially per host and in parallel across hosts.
- **Do not enable Ktor's `HttpCache`.** UCI sends `cache-control: max-age=31536000` (1 year), so the program would freeze. Keep our own cache in the service layer.
- Don't add cache-busting query params, and don't send cookies to UCI (`Vary: Cookie` → it would bypass their CDN). CinemaxX is the only source that needs cookies (the guest token).
- Set the response body limit to ≥ 4 MB (Yorck is 3 MB raw, UCI 1.3 MB) and always send `Accept-Encoding: gzip`.
- **Host denylist** in the client for the booking hosts above. They may only be built as links, never fetched.
- Always HTML-unescape and trim titles (entities and trailing spaces appear in Yorck, UCI, CinemaxX and berlin.de). CineStar uses `showtime.name` as a shortened title, so take the title from `show.title`.
- Never hard-code a Yorck `buildId`: it changed twice in 25 minutes. Parse `/filme` HTML instead of `/_next/data/…`.

## 9. Decisions (owner, 2026-11-28)

1. **Refresh schedule (changed 2026-12-02): 06, 10, 14, 18 and 22 o'clock Europe/Berlin**, about 200 requests a day, plus on demand by listed users. Until then: once a day at 14:00. The original decision follows.
   **Refresh schedule: once a day at 14:00 Europe/Berlin, plus on demand.** There is no interval job. One run fetches **today and tomorrow** from all sources (~37 requests). In addition, a refresh can be triggered by a request (e.g. `POST /api/refresh`). Consequences for the design:
   - The 14:00 run also fetches tomorrow's full program. Until the next run, mornings are therefore served from the previous day's snapshot.
   - **On-demand refresh needs a cooldown** (proposal: ignore it if the last refresh is < 15 min old). The REST API starts without auth, so otherwise anyone could trigger ~37 upstream requests per call.
   - **Cold start** (proposal): a Railway restart empties the in-memory cache, so an empty cache also counts as "on demand", and the service fetches on startup. Otherwise it would be empty until 14:00.
   - With data that can be up to a day old, every response shows `fetchedAt` per source. The stale and not-yet-published rules from §4 still apply per fetch.
2. **Gaps keep earlier data (changed 2026-12-02).** A cinema that no source covers any more for a day keeps the showtimes of an earlier load, marked with its time. Everything else is replaced, as originally decided:
   **No snapshot merge.** The service shows exactly what the sources listed at the last fetch; each fetch replaces the previous one. Showings that have already started are filtered out by `from` anyway.
3. **Detailed version model:** `sealed interface Version` with `DF`, `OmU`, `OmeU`, `OV`, `DFmeU` (German with English subtitles), `Dub(language)` (e.g. CineStar's Ukrainian dubs) and `Unknown(raw)`. `is3D` is a separate flag.
4. **Cinema list unchanged:** the 48 cinemas in the YAML. No extra chain cinemas outside the ring, the Planetarium is not hidden, and Kino Zukunft stays out.

**Open verification items (no decision needed, scheduled for later phases):**
- On a **Tuesday/Wednesday**, check when Thursday's program appears in each source, and confirm the `NotYetPublished` logic.
- A **stale berlin.de page** has not been captured yet, so there is no fixture for it. Capture one when a cinema misses the week update. Until then, build a synthetic fixture.
- **Thin berlin.de programs:** check Filmkunst 66 (1 showtime), KLICK (5) and Babylon Mitte against the cinemas' own sites.
- **First live refresh (2026-11-29 13:14, Phase 3):** 202 s, 555 showtimes today and 436 tomorrow. Yorck, CineStar and UCI current; CinemaxX 401 (token change, fixed the same day, see cinemaxx.md), served from berlin.de meanwhile. berlin.de lists Filmkunst 66 only for today, so tomorrow it is stale. The berlin.de film-page limit (40 per refresh) left 86 films without genres on the cold start; the owner then raised it to 150, so a cold start gets every genre in one refresh.
- **Second live refresh (2026-11-29 19:52, Phase 5, limit 150):** 311 s, 341 showtimes today (from 19:52) and 433 tomorrow. All four chains current, berlin.de partial (only Filmkunst 66 stale for tomorrow), no fallbacks needed. Genre filter on tomorrow's 103 films: 6 excluded as horror (by Yorck/UCI/CinemaxX/berlin.de genres, e.g. *Hokum* via UCI "Horrorfilm"), 18 unclear: 16 without any genre (sneaks, event series, festival slots) and 2 with only berlin.de's "Thriller".
- **Smoke check (2026-11-29 20:39, Phase 9, program pages only):** 58 s, all four chains current, berlin.de partial (only Filmkunst 66 stale for tomorrow again); 297 showtimes for the rest of today at all 48 cinemas, 433 for tomorrow at 47.
- **berlin.de drops the current day early (2026-12-02, Wednesday):** at 14:00 it listed the day, at 19:42 its first listed day was Thursday, for all 30 cinemas. Presumably the switch to the new film week. The service therefore saves its snapshot and doesn't refetch after a restart.
- **UCI from Railway:** a Cloudflare challenge in every refresh since the first deploy (2026-11-29), while it works from a home connection. Not circumvented; berlin.de is the fallback.
- **Filmkunst 66:** berlin.de answers HTTP 410 since 2026-12-01, so the cinema has no source.
- **Arsenal's house number:** berlin.de has Gerichtstr. 53, while 35 is commonly given. The answer could move it across the 146 m ring margin.

## 10. Fixture inventory (main files)

| Source | Main fixtures in `research/samples/…` |
|---|---|
| yorck | `filme.html` (1 session today, tomorrow complete), `filme_3.html` (**today empty**), `nextdata_de_filme_*.json` (film detail with `additionalLabels`), `nextdata_wrong_buildid.html` (404) |
| cinestar | `api_cinema_3_show.json`, `api_cinema_9_show.json`, `api_cinema_9_show_noAppVersion_cached-older.json` (**stale CDN copy**), `api_show_*.json` |
| uci | `kinoprogramm-berlin-east-side-gallery-82-list.html` (+ 43, 44) |
| cinemaxx | `films-1107-2026-11-29.json` (tomorrow), `films-1107-2026-11-28.json` (today, thin), `films-1107-2026-12-03-empty.json` (**not published**), `films-1107-nodate.json` (after-midnight sessions) |
| berlin-de | `kinodetail-30200-fsk.html`, `-30241-zoo-palast.html` (several rows per date), `-30158-babylon-kreuzberg.html` (`DFmEnglU`), `-31574-mc-templin.html` (**closed today**), `-99999999-nonexistent.html` (**410**), `filmdetail-*.html` |

In Phase 9, copy the fixtures each test needs into `src/test/resources/fixtures/`, renamed by scenario (e.g. `cinemaxx/not-published.json`).

---
Tech stack research for Phases 1, 7, 8 and 10 (versions, MCP SDK, WorkOS, Railway) is in [`docs/research/stack.md`](research/stack.md). It is summarised separately because it isn't about sources.
