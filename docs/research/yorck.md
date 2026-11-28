# Source research: Yorck Kinogruppe (yorck.de)

**Verdict: usable with caveats.** Researched Sat 2026-11-28, 22:37–22:58 CET, ~25 polite requests to www.yorck.de (UA `cinema-berlin-research/0.1 (personal non-commercial showtime research)`, 1 req/s).
One request (`/filme`) returns every future session of all 14 cinemas as embedded JSON. Main caveats: snapshot only contains
sessions that had not yet started at page generation (today's past shows disappear), `buildId` changes on every deploy, secondary genres need a per-film request.

## 1. Delivery mechanism
- Next.js **pages router** on Vercel: `<script id="__NEXT_DATA__" type="application/json">`, `/_next/static/<buildId>/_buildManifest.js`,
  headers `server: Vercel`, `x-powered-by: Next.js`; no `self.__next_f.push` (not app router). Pages are SSG/ISR: `"gsp":true`, `__N_SSG:true`, `x-vercel-cache: HIT`, `age: 17…541`.
- Data behind it: **Contentful** (space `4mws6uyas4ta`; content types `film`, `session`, `cinema`, `elementSpecial`), fed from **Vista** ticketing
  (film IDs `HO00006070`, cinema IDs `1001…1019`, session IDs `<vistaCinemaId>-<vistaSessionId>`).
- Showtimes are **embedded JSON** in `__NEXT_DATA__` (also served as `/_next/data/<buildId>/de/filme.json`). The server HTML does *not* contain the times; they are rendered client-side from that JSON. No JSON API is called later for listings.
- Session query (shared code in `pages/_app-*.js`, webpack module 63233): `content_type:"session", "fields.startTime[gte]": new Date().toISOString(), "fields.school": false, limit:1000` (paginated) → **only sessions starting after page generation**. The client film model additionally drops sessions with start ≤ now.
- Other hosts found in `_app.js` (client only, **not used, not tested**): `uq8lgoj7z2.execute-api.eu-central-1.amazonaws.com/production/api` (Vista proxy: orders, seat plans, tickets), `rbfmu7cs19.execute-api…/production` (auth/membership), and a Contentful CDA client whose access token is embedded in the bundle. These are internal ticketing/account backends and an internal key, not a published API → do not use.

## 2. Endpoints
No auth, no cookies, no special headers, no bot challenge observed (plain curl + custom UA → 200). No pagination (one document).
```bash
UA='cinema-berlin-research/0.1 (personal non-commercial showtime research)'
# A) primary, buildId-independent: HTML with embedded JSON (3.0 MB, ~370 KB gzip)
curl -sS --compressed -A "$UA" 'https://www.yorck.de/filme'            # parse __NEXT_DATA__ -> .props.pageProps, .buildId
# B) same pageProps as pure JSON (2.4 MB, ~330 KB gzip); needs current buildId
curl -sS --compressed -A "$UA" 'https://www.yorck.de/_next/data/<buildId>/de/filme.json'   # -> .pageProps
# C) optional film detail (secondary genres, original language, director, year, cast): ~5 KB gzip
curl -sS --compressed -A "$UA" 'https://www.yorck.de/_next/data/<buildId>/de/filme/la-bola-negra.json' # -> .pageProps.film
# D) optional per cinema (fallback / cross-check): .pageProps.filmsSpecials[] (+ .cinema, .presaleFilms)
curl -sS --compressed -A "$UA" 'https://www.yorck.de/_next/data/<buildId>/de/kinos/kino-international.json'
# E) cinema master data (14 entries): /kinos -> .props.pageProps.cinemas[]
```
- B/C/D: locale segment `de` is required (default locale; `en` exists, untested). `content-type` is (wrongly) `text/html; charset=utf-8` – parse body as UTF-8 JSON regardless.
- Unknown/old buildId → **HTTP 404** HTML page (`x-matched-path: /de/404`). Happened live **twice in 25 min**: `tLhuJk0ecveHLYCMOk7FY` (≤22:35) → `x6a9FDO37DbgvlANgUJW1` (~22:44) → `IIpu6HB7DcYZ24aEvUn8e` (~22:54 CET). Looks like frequent (possibly scheduled ~10 min) redeploys; a cached buildId is useless after minutes.
- `/filme` pageProps: `films[]` (123; each `fields.sessions[]`), `specials[]` (45; each `fields.sessions[]` + `assignedFilms`), `comingSoon[]` (55; `sessions` always `[]`), `top5PromotedSpecials`, `activeDates`, `banners`, `metaData`.
- **`films[]` is not complete**: 18 sessions exist only under `specials[]` (e.g. today 22:45 Rollberg "Creepy Crypt"/Black Friday, tomorrow 11:00 Kino International "Literatur LIVE …", tomorrow 17:00 delphi LUX "Die Ideen" festival show). `films ∪ specials` (dedupe by session `sys.id`) = 584 sessions, verified identical to the per-cinema pages for `rollberg` (60) and `kino-international` (53).

Trimmed example (`pageProps.films[1]`, real values):
```json
{"sys":{"id":"HO00006070"},
 "fields":{"title":"La Bola Negra","vistaId":"HO00006070","slug":"la-bola-negra","runtime":155,"mainLabel":"Drama",
  "fsk":12,"releaseDate":"2026-11-19","distributor":"Pandora","tagline":"Gewinner Beste Regie in Cannes 2026","yorckPick":false,
  "descriptors":["Gewalt","Verletzung","Belastende Szenen"],"heroImage":{"fields":{"image":{"fields":{"file":{"url":"//images.ctfassets.net/…"}}}}},
  "sessions":[{"sys":{"id":"1012-7508"},"fields":{"startTime":"2026-12-02T16:30:00+01:00","formats":["DF"],
               "cinema":{"fields":{"name":"Cinema Paris","accessibility":"Bedingt zugänglich"}}}}, …]}}
```
Special: `{"sys":{"id":"0000000003"},"fields":{"title":"Creepy Crypt ","slug":"creepy-crypt","type":"Film Series","category":"Filmreihe","assignedFilms":{"fields":{"title":"Black Friday"}},"startDate":…,"sessions":[{"sys":{"id":"1003-41541"},"fields":{"startTime":"2026-11-28T22:45:00+01:00","formats":["OV","Creepy C"],"cinema":{"fields":{"name":"Rollberg",…}}}}]}}`
Film detail adds: `additionalLabels` (e.g. `["Action","Abenteuer"]`), `originalTitle`, `originalLanguage` ("Spanisch"), `director`, `cast`, `year`, `countries`, `tmdbId`, `about` (HTML), `hideFromFilmList`, `presale`; its `sessions[]` equals the list entry's (66 = 66 for la-bola-negra).

## 3. robots.txt and terms
- `https://www.yorck.de/robots.txt` (200, served by Next.js): `User-agent: *` → `Allow: /` (lines indented with spaces; no `Disallow` active, the only `Disallow: /` is commented out). No crawl-delay. All paths used here are allowed.
- API hosts: `uq8lgoj7z2…` / `rbfmu7cs19…` `/robots.txt` → 403 `{"message":"Forbidden"}`; `cdn.contentful.com/robots.txt` → 401. Irrelevant (not used).
- Impressum (`/impressum`) contains short "Nutzungsbedingungen": the site is provided for personal use ("Wir stellen Ihnen unsere Website zum persönlichen Gebrauch bereit"), schedule errors/short-notice changes possible, content protected by trademark/copyright and not to be used without consent. Poster/trailer/director/runtime data partly comes from TMDb.
- AGB (`/agb`) only cover the ticket shop/membership (§1–§13: Vertragsschluss, Preise, Widerruf, Bild-/Tonaufnahmen …). **No clause on automated access, crawling or scraping** found in AGB or Impressum.
- Assessment: personal, non-commercial, low-frequency reading of factual showtimes fits "persönlicher Gebrauch"; do not republish images/texts (copyright), store only facts (title, time, cinema, version, genre), link back to yorck.de.

## 4. Freshness / coverage
- Snapshot generation time ≈ response `Date` − `Age` (e.g. `Date 21:43:53 GMT`, `Age 541` → generated 21:34:52Z). Observed ages 17–541 s; `cache-control: public, max-age=0, must-revalidate` gives no revalidate interval. Snapshots observed: ~22:35, ~22:44, ~22:54 CET (the last two came with new deploys) → data is typically ≤ ~10–15 min old (not verified at other times of day).
- At 22:35/22:44 CET the data covered **2026-11-28 22:45 → 2027-06-02**. Full weekly program (Kinowoche Thu–Wed) through **Wed 2026-12-02**: 29.11: 148, 30.11: 103, 01.12: 100, 02.12: 104 sessions; afterwards only presales/specials (≤ 8/day).
- **Today 28.11.: only the not-yet-started remainder** is present – at research time exactly 1 session (Rollberg 22:45). Earlier shows of the day are dropped from the snapshot and cannot be recovered from this source. Verified: the 22:54 snapshot (`filme_3.html`) no longer contains the 22:45 session → 0 sessions for 28.11.
- **Tomorrow 29.11.: present for all 14 cinemas** (delphi LUX 30, Kant Kino 21, FaF 21, Rollberg 16, Passage 14, Blauer Stern 9, Yorck 8, Babylon 7, Capitol/Paris/Delphi Filmpalast/International 4 each, Neues Off 3, Odeon 3).
- `activeDates[]` (32 days): `active` = day has ≥ 1 remaining session (28.11. flipped to `false` in the 22:54 snapshot). Its timestamp is ≈ generation time − 9 h (`2026-11-28T12:44:08.216Z` for a snapshot generated ~21:44:25Z), so near midnight its date is off. The server-rendered "Heute dd.mm." tab label on film pages is likewise fixed at generation time.
- Conversely a snapshot can still contain sessions that started after it was generated (at 22:47 the 22:44 snapshot still listed the 22:45 show) – filter by `now` yourself if "upcoming" is needed.

## 5. Fields and mapping
| Target | Source (`films[i]` / `sessions[j]`) | Notes |
|---|---|---|
| film id | `films[].sys.id` == `fields.vistaId` | Vista film code, e.g. `HO00006070`; unique |
| film title | `fields.title` | German release title; specials-only sessions: `special.fields.assignedFilms.fields.title` (special `title` may have trailing space) |
| slug | `fields.slug` | `/filme/<slug>`; specials `/specials/<slug>` |
| start | `sessions[].fields.startTime` | ISO-8601 local time **with offset**: `2026-11-29T11:00:00+01:00` (`+02:00` in summer) → `OffsetDateTime`, zone Europe/Berlin. No end time in listing. Unsorted. |
| session id | `sessions[].sys.id` | `1003-41541` = `<cinemaVistaId>-<sessionId>` |
| cinema | prefix of session id (`1003`) | `cinema.fields` has only `name` (`"Blauer Stern "` with trailing space!) and `accessibility` |
| language/version | `sessions[].fields.formats[]` | list of raw tags, see below |
| genre | `fields.mainLabel` (list); `additionalLabels[]` only in film detail | e.g. Panem: main `Science Fiction`, additional `["Action","Abenteuer"]` |
| runtime | `fields.runtime` (int, minutes) | present for all 123 films |
| other | `fsk` (0/6/12/16/18/null), `releaseDate` (`YYYY-MM-DD`), `distributor`, `tagline`, `descriptors[]`, `yorckPick` | |
| booking URL | `https://www.yorck.de/filme/<slug>` (recommended) | site deep link: `/checkout/tickets?sessionid=<sessionId>` (or `/checkout/seats?…` when `allocatedSeating`, a flag not in listing data); route returns 200, but opening it starts a Vista order in the browser |

Raw `formats` combinations seen (566 film sessions): `DF` 205, `OmU` 204, `OmeU` 50, `OV` 17, `DF,KF` 15, `OmU,SV` 15, `3D,DF` 12, `OmeU,Festival,SV` 9, `OmeU,SV` 7, `DF,Sneak` 4, `OmU,Festival,SV` 4, `OmU,Creepy C` 4, `OmU,Mongay` 3, `Sneak` 2, `OmU,OmeU,SV` 2, `OmeU,Mongay` 2, `OmeU,InTheMood` 2, `OmU,InTheMood` 2, `OV,SV` 2, `DF,SV` 2, `OmU,Sneak` 1, `OmU,DF,SV` 1, `OV,Mongay` 1; specials only add `Lesung`, `OV,Festival,SV`, `OV,Creepy C`.
- Language tags (client whitelist in `_app.js`: `["DF","OmU","OV","OmeU","OmdeU","70mmDE","70mmOV"]`; seen: `DF`, `OmU`, `OmeU`, `OV`). Site labels: DF "Deutsche Fassung", OmU "Original mit deutschen Untertiteln", OmeU "Original mit engl. Untertiteln", OV "Originalversion". `OmdeU`/`70mm*` not seen. No `OmenglU`, no "engl. OF".
- Attribute tags: `3D`, `KF` (children's film – inferred), `SV` (special screening – inferred), `Sneak`, `Festival`, `Lesung`, series tags `Creepy C`, `Mongay`, `InTheMood`. Some sessions carry two language tags (`OmU,OmeU`; `OmU,DF`) → keep all, don't assume one.
- Sessions with no language tag exist (`["Sneak"]`).

## 6. Cinema identifiers
| Cinema | Vista ID (= Contentful `sys.id`, session-id prefix) | slug (`/kinos/<slug>`) | `name` in data | shortName |
|---|---|---|---|---|
| Yorck | 1004 | `yorck` | Yorck | YOR |
| Passage | 1007 | `passage` | Passage | PAS |
| Neues Off | 1006 | `neues-off` | Neues Off | OFF |
| Rollberg | 1003 | `rollberg` | Rollberg | ROL |
| Babylon Kreuzberg | 1002 | `babylon-kreuzberg` | Babylon Kreuzberg | BAB |
| Odeon | 1008 | `odeon` | Odeon | ODE |
| delphi LUX | 1001 | `delphi-lux` | delphi LUX | LUX |
| Kant Kino | 1019 | `kant-kino` | Kant Kino | KAN |
| Filmtheater am Friedrichshain | 1010 | `filmtheater-am-friedrichshain` | Filmtheater am Friedrichshain | FAF |
| International | 1009 | `kino-international` | Kino International | INT |
| Delphi Filmpalast | 1013 | `delphi-filmpalast` | Delphi Filmpalast | DEL |
| Cinema Paris | 1012 | `cinema-paris` | Cinema Paris | PAR |
| Capitol Dahlem | 1005 | `capitol-dahlem` | Capitol Dahlem | CAP |
| Blauer Stern | 1011 | `blauer-stern` | `"Blauer Stern "` (trailing space) | BST |

`/kinos` also gives `address`, `district`, `coordinates{lat,lon}`; all 14 have sessions in `/filme`.

## 7. Recommended adapter strategy
Per refresh (today + tomorrow): **1 request**, plus optional cached detail requests.
1. `GET https://www.yorck.de/filme` (`Accept-Encoding: gzip`, custom UA). Extract `__NEXT_DATA__` (regex on `<script id="__NEXT_DATA__" type="application/json"[^>]*>(.*?)</script>`, JSON-decode). This needs no buildId. (Alternative: JSON variant B with cached buildId; on 404 re-read buildId from the HTML and retry once.)
2. Collect sessions from `films[].fields.sessions[]` **and** `specials[].fields.sessions[]`, dedupe by `sys.id`; prefer film context (vistaId, slug, runtime, mainLabel); for specials-only sessions use `assignedFilms.fields.title` + special slug.
3. Cinema = session-id prefix → table in §6 (don't match on `name`; `.trim()` if you do). Parse `startTime` as `OffsetDateTime`, convert to `Europe/Berlin`, filter local date ∈ {today, tomorrow}.
4. Secondary genres: `GET /_next/data/<buildId>/de/filme/<slug>.json` only for films playing today/tomorrow (46 on 28/29.11) **not yet cached**; cache by `vistaId` for days. First run ≈ 46 req at 1 req/s, later runs ~0–5.
5. Stale detection: (a) `generatedAt = Date − Age`; warn if > ~1 h old; (b) require ≥ 1 session for *tomorrow* for most cinemas (absence of today's sessions late in the day is normal); (c) max session date must be ≥ tomorrow; (d) `x-vercel-cache: STALE` → the snapshot is old and a regeneration was triggered: refetch once after ~10 s.
6. Run the main refresh early (e.g. 06:00–09:00) to capture today's full program; later refreshes can only add/remove future shows, so **merge** instead of replacing (keep already-past sessions of today from the earlier snapshot).

Pitfalls
- buildId changes on deploys (observed twice within 25 min) → `/_next/data` 404; HTML variant avoids it. Never hard-code a buildId.
- Today's started/past sessions vanish from each new snapshot (server `startTime[gte] now`).
- `films[]` misses specials-only sessions; `comingSoon[].sessions` is always empty; list order is not chronological.
- Trailing spaces in names/titles (`"Blauer Stern "`, `"Creepy Crypt "`); special `startDate/endDate` are local times wrongly suffixed `Z` – use session `startTime` only.
- `formats` mixes language and event tags; multiple language tags possible; unknown tags must be tolerated.
- Large payload (~370 KB compressed, 3 MB raw); always send `Accept-Encoding: gzip`. UTF-8 everywhere (umlauts, `–`, `„“`); `about` fields contain HTML.
- No rate limit/bot protection observed; stay ≤ 1 req/s and a few refreshes per day.

## 8. Saved samples (`research/samples/yorck/`, raw, untrimmed; `*.headers.txt` = response headers)
| File | Content |
|---|---|
| `robots.txt` | yorck.de robots.txt |
| `robots_<host>.txt` | 403/401 bodies of the API hosts' `/robots.txt` |
| `filme.html` | `/filme` HTML, buildId `tLhuJk0ecveHLYCMOk7FY`, generated ~22:34:52 CET (today: 1 session, tomorrow complete) – **main fixture for strategy A** |
| `filme_2.html` | `/filme` HTML after deploy, buildId `x6a9FDO37DbgvlANgUJW1`, generated ~22:44 CET (same 584 sessions) |
| `filme_3.html` | `/filme` HTML, buildId `IIpu6HB7DcYZ24aEvUn8e`, generated ~22:54 CET: 583 sessions, **none for today** (22:45 show dropped), `activeDates[0].active=false` – fixture for the "today empty" case |
| `nextdata_de_filme.json` / `nextdata_de_filme_build2.json` | `/_next/data/<buildId>/de/filme.json` for the old/new build – fixtures for strategy B |
| `nextdata_de_filme_la-bola-negra.json`, `nextdata_de_filme_die-tribute-von-panem-sunrise-on-the-reaping.json` | film detail JSON (`additionalLabels` 1 resp. 2 entries) |
| `film_la-bola-negra.html` | film detail HTML (`__NEXT_DATA__` + "Heute 28.11." tab, no times in markup) |
| `kinos.html` | cinema list with Vista IDs, slugs, addresses, coordinates |
| `kino_rollberg.html`, `nextdata_de_kinos_kino-international.json` | per-cinema page (HTML resp. data JSON) |
| `nextdata_wrong_buildid.html` | 404 response for an unknown buildId |
| `_buildManifest.js`, `js/_app.js`, `js/filme_id.js` | JS bundles used as evidence (session query, formats, checkout routes) |
| `legal/agb.html`, `legal/impressum.html` | AGB and Impressum/Nutzungsbedingungen |
