# Source research: cinestar.de (CineStar Cubix, Kino in der KulturBrauerei)

Researched Sat 2026-11-28, 22:37–22:50 Europe/Berlin, plain `curl`, UA `cinema-berlin-research/0.1 (personal non-commercial showtime research)`, 18 requests to www.cinestar.de + 1 to webticketing3.cinestar.de (robots.txt only).

**Verdict: usable.** The site's own React frontend loads the complete per-cinema program from a public, unauthenticated JSON API on the same host. robots.txt allows `/api/`.

## 1. Delivery mechanism

- Cinema HTML (`https://www.cinestar.de/kino-berlin-cubix-am-alexanderplatz`, 70 KB) contains **no showtimes**: zero hits when searching for showtime IDs or times. It holds only a JSON-LD `MovieTheater` block, a React mount `<div id="cinestar-fp">`, and an inline config: `window.React = { apiDomain: 'https://www.cinestar.de', currentCinemaId: 3, ... }`.
- The bundle `/build/app.5c1efd15607c12818244.js` defines `apiDomain + "/api/cinema/%%CINEMA_ID%%/show/"`. Its fetch wrapper appends `?appVersion=1.6.0` (constant in the bundle) and sets `credentials: "same-origin"`.
- So this is a **JSON API loaded client-side**. API paths found in the bundle: `/api/cinema/`, `/api/cinema/{id}/show/`, `/api/cinema/{id}/show/no-showtimes/`, `/api/cinema/{id}/preview/`, `/api/show/{showId}`, `/api/movie/{movieId}/`, `/api/attribute/`, `/api/attribute/group/`, `/api/showtime/group/`, `/api/faq/...`, `/api/raffle/`.

## 2. Endpoints

| Endpoint | Purpose | Cache (`cache-control`) |
|---|---|---|
| `GET /api/cinema/?appVersion=1.6.0` | all 42 cinemas: `id`, `cinemaNumber`, `name`, `city`, `slug`, `ticketingLink` | `public, s-maxage=3600` |
| `GET /api/cinema/{id}/show/?appVersion=1.6.0` | **primary**: every show (film/event) with all its future showtimes for one cinema | `public, s-maxage=600` |
| `GET /api/show/{showId}?appVersion=1.6.0` | one show plus `duration` (min), `eventType`, `teaser`/`description` (HTML) | – |
| `GET /api/movie/{movieId}/` | film master data: `duration`, `ovTitle`, `productionYear`, `productionCountry`, `distributor`, `fsk` | – |
| `GET /api/attribute/` / `/api/attribute/group/` | code→label (`OMU`→"OmU (Original mit Untertitel)"; `AUDIO_*` labels are `null`) / code-set→heading | – |

- **No auth, no keys, no cookies.** No `Set-Cookie` header on any response. No special headers needed; the custom UA gets HTTP 200. No bot protection seen (reCAPTCHA on the page is only for forms). Responses are served from a CDN (`x-cache: HIT`, `age`), with no ETag or Last-Modified. gzip is supported: about 16–20 KB compressed vs 125–157 KB raw.
- **No pagination and no date parameter.** One call returns the whole program for one cinema: Cubix had 57 shows and 387 showtimes, KuBra 68 shows and 250 showtimes. Filter by date yourself.
- JSON is pure ASCII with `\uXXXX` escapes and `\/` (PHP `json_encode` style). Any JSON parser handles it.
- `appVersion` is optional: the call works without it and returns the same structure. But it is part of the CDN cache key (see §4).

```bash
UA='cinema-berlin-research/0.1 (personal non-commercial showtime research)'
curl -sS --compressed -A "$UA" -H 'Accept: application/json' 'https://www.cinestar.de/api/cinema/3/show/?appVersion=1.6.0'
curl -sS --compressed -A "$UA" -H 'Accept: application/json' 'https://www.cinestar.de/api/cinema/9/show/?appVersion=1.6.0'
```

Trimmed `/api/cinema/3/show/` element (the top level is an array of these):
```json
{"_type":"movie","id":228168,"cinema":3,"blockbuster":true,
 "title":"Die Tribute von Panem - Sunrise on the Reaping","subtitle":"Action","genres":["Action"],
 "attributes":{"0":"2D","1":"Flmzlg0200","2":"LANG_DE","3":"FSK_12","25":"AUDIO_OV","27":"LANG_EN","28":"OV"},
 "showtimes":[{"id":4105708,"name":"Tribute von Panem - Sunrise on the Reaping","cinema":3,
   "datetime":"2026-11-29 13:50 CET","emv":190520,"fsk":12,"systemId":"262508","system":"vista",
   "show":228168,"attributes":["2D","Flmzlg0200","LANG_DE","FSK_12","BarrierFree","Wheelchair"],"screen":352}],
 "date":"2026-11-19 00:00 CET","movie":29958,"startDate":"2026-11-19 00:00 CET","screeningWeek":2,
 "detailLink":"/kino-berlin-cubix-am-alexanderplatz/film/die-tribute-von-panem-sunrise-on-the-reaping",
 "showtimeSchedules":[{"id":1116,"datetime":"2026-10-29 00:00 CET","startDatetime":null,"endDatetime":null,
   "text":"Der Vorverkauf startet am 29.10.","type":null}],"showtimeSchedule":null,"poster":"https://...","trailer":9446}
```

## 3. robots.txt and terms

- `https://www.cinestar.de/robots.txt` (served as `application/json`, but it is plain text) for `User-agent: *` disallows only `/app_dev.php`, `/app.php` and `/admin`, and lists a sitemap. **`/api/` and the cinema pages are allowed.**
- `https://webticketing3.cinestar.de/robots.txt` (the booking host): `User-agent: *` / `Disallow: /`. **Never fetch booking URLs.** Only build them as links for users.
- Terms (`/…/nutzungsbedingungen`) say the website is provided "zum persönlichen Gebrauch" (for personal use). Showtimes may contain errors or change at short notice. Content is protected by trademark and copyright law and may not be used without the rights holder's consent. Neither the Nutzungsbedingungen, the AGB (ticketing/loyalty) nor the Impressum has any clause on automated access, scraping, bots, or a text-and-data-mining reservation. Operator: CMS Cinema Management Services GmbH & Co. KG, Lübeck.
- Assessment: personal, non-commercial, low-rate use of the public JSON the site itself loads (2 requests per refresh) fits these terms. Do not republish posters or descriptions.

## 4. Freshness (observed 2026-11-28 ≈22:38)

| Date | Cubix (3) showtimes | KuBra (9) showtimes |
|---|---|---|
| Sa 28.11 (today) | 5 (all ≥ 22:50) | 5 (all ≥ 22:45) |
| **Su 29.11 (tomorrow)** | **36** | **31** |
| Mo 30.11 – We 02.12 | 28 / 27 / 28 | 15 / 24 / 24 |
| Th 03.12 onward | sparse events and presales up to 2027-06-05 | festival events 03–06.12, presales to 2027-03-31 |

- **Today and tomorrow are both present.** The regular program runs through the end of the current cinema week (Thursday–Wednesday, so up to We 02.12). After that only events and presales appear.
- Text in the bundle says showtimes are updated every **Tuesday** for the coming cinema week ("Die Spielzeiten sind ab Dienstag verfügbar"). So Thursday's program should appear on Tuesday. The fragile edge case is Wednesday, when "tomorrow" (Thursday) depends on that update.
- **Showtimes that have started are dropped from the API.** A cached KuBra copy generated around 22:23 still had the 22:20 show `4108005`. The copy generated around 22:38 did not. Late in the evening, "today" therefore legitimately has few or zero entries.
- CDN staleness: `s-maxage=600`, but an `age: 1104` response was served for the URL without `appVersion` (an older copy, which still had the started show). With `?appVersion=1.6.0` the observed `age` was 28–63 s.

## 5. Fields and mapping

**Show** (one film or event at one cinema):
- `_type`: `"movie"` or `"event"`.
- `id` is **per cinema**: "Wie verhext" is 230133 at Cubix and 230253 at KuBra. `movie` is the cross-cinema film ID (27547 at both). It is absent on many events.
- `title` is the display title; use this one.
- `subtitle` is the primary genre for movies (`Action`, `Trickfilm`, `Drama`, `Komödie`, `Dokumentarfilm`, `Kinderfilm`, `Horror`, `Thriller`, `Abenteuer`, `Fantasy`, or `null`). For events it is the event type (`Event`, `Sondervorstellung`, `Preview`, `Sneak`).
- `genres` lists all genres (e.g. `["Fantasy","Trickfilm"]`, `["Drama","Kriminalfilm","Thriller"]`). It can be `[]` or missing on events.
- Other fields: `startDate` (release date), `endDate`, `screeningWeek`, `blockbuster`, `relatedShows`, `detailLink` (relative; prefix `https://www.cinestar.de`), `poster`, `trailer`, `event`.
- **Show-level `attributes` is a JSON object with numeric string keys for movies and an array for events.** Use the showtime-level `attributes` instead, which is always an array.

**Showtime:**
- `id` (int), `systemId` (string, the Vista session).
- `datetime` is `"yyyy-MM-dd HH:mm CET|CEST"`. It is Berlin wall-clock time with a zone *abbreviation*, not a numeric offset (632 × CET, 5 × CEST, all CEST dates in summer). Parse it as a `LocalDateTime` in `Europe/Berlin` and use the abbreviation to resolve the DST fall-back hour.
- Other fields: `screen` (int ID; Cubix 348–356, KuBra 266–273, no names), `fsk`, `emv` (Entertainment Media Verlag film ID, the same as `/api/movie` `emv`), `show` (back-reference).
- `name` is a shortened title plus a version marker, with leading articles dropped ("Perfekte Urlaub", "Regenbogenfisch"). For events it has the date and time appended: `"RBO: Der Nussknacker (2026) - 29.11.2026 | 16:30 Uhr"`.
- Runtime is not in the list. Get it from `duration` on `/api/show/{id}` (works for movies and events: 159, 103, 91) or on `/api/movie/{movie}/`.
- **Booking URL**: `cinema.ticketingLink.replace("%SYSTEM_SESSION_ID%", systemId)`, taken from the bundle. Example: `https://webticketing3.cinestar.de/?cinemaId=46776&movieSessionId=262626`.

**Exact raw markers seen.**
- Showtime attributes:
  - Language and version: `LANG_DE`, `LANG_EN`, `LANG_UK`, `LANG_ES`, `LANG_IT`, `LANG_FR`, `LANG_JA`, `LANG_KO`, `LANG_ALL`, `OV`, `OMU`, `SUBS`, `AUDIO_OV`, `AUDIO_OmU`, `AUDIO_OmeU`
  - Format and premium: `2D`, `3D`, `Infinity`, `Recliner`
  - Event and series: `SoVo`, `ET_EVENT`, `ET_SONDERVORSTELLUNG`, `ET_PREVIEW`, `ZGP_CINESPECIAL`, `ZGP_PREVIEW`, `ZGP_HAPPY_FAMILY`, `ZGP_SENIORENKINO`, `ZGP_MEIN_ERSTER_KINOBESUCH`, `ZGP_CINELADY`, `ZGP_LOKALE_SPECIALS`, `CineSpecia`, `CineAnime`, `HappyPrev`, `Klass.Prev`, `ErsterKino`, `CL`, `Happy Fami`, `kleinkind`
  - Age rating: `FSK_0`, `FSK_6`, `FSK_12`, `FSK_16`, `FSK_99`
  - Surcharge: `Flmzlg0050`, `Flmzlg0100`, `Flmzlg0150`, `Flmzlg0200`
  - Accessibility: `BarrierFree`, `Wheelchair`
  - Other: `Alt ConEFF`, `Alt ConEFP`, `Alt ConUFF`, `Alt ConUFP`, `AltConFEFP`, `AltConFFFP`
- Markers in `name`: `(OV)`, `(OmU)`, `(ukr.)`, `(ukr. OmeU)`, ` 3D`, `(LIVE)`, `(Best of Cinema)`, `(2026)` (year disambiguator), and `OmU` without parentheses.

Observed combinations (showtime attributes → meaning):

| Attributes (language-relevant subset) | `name` marker | Meaning | Count |
|---|---|---|---|
| `LANG_DE` only (no `OV`/`OMU`/`AUDIO_*`) | none / ` 3D` | German version (DF) | Cubix 171, KuBra 79 movies |
| `AUDIO_OV`,`OV`,`LANG_EN` | `(OV)` | English original, no subtitles | Cubix 177 |
| `AUDIO_OmU`,`OV`,`OMU`,`SUBS`,`LANG_EN` (or `LANG_ES`) | `(OmU)` | Original with German subtitles | KuBra 129 |
| `OV`,`LANG_UK`,`LANG_ALL`, **no `AUDIO_*`** | `(ukr.)` | **Ukrainian dub** of an English film, so `OV` is misleading | Cubix 6 |
| `AUDIO_OmeU`,`OV`,`OMU`,`SUBS`,`LANG_UK` | `(ukr. OmeU)` | Ukrainian original with English subtitles | Cubix 1 |

Recommended rule:
1. If an `AUDIO_*` attribute is present, use it (`AUDIO_OV`→OV, `AUDIO_OmU`→OmU, `AUDIO_OmeU`→OmeU).
2. Otherwise, `OV` + a non-DE/EN `LANG_xx` means a foreign-language dub.
3. Otherwise, `LANG_DE` means DF.
4. Always cross-check against the `name` suffix.

**Events need care.** Their attributes are inconsistent:
- Starlight Express has `AUDIO_OV` and also `OMU`/`SUBS`, with the name `(OV)`.
- The Royal Ballet Nutcracker has `AUDIO_OmU` together with `LANG_DE`.
- One Cubix `(OV)` event has only `LANG_EN`.
- All of KuBra's **"AROUND THE WORLD" festival** (`AW14F:` names, 24 showtimes, 29.11–05.12) are tagged just `2D, LANG_DE, FSK_99`, although many of the films are foreign-language. Treat their version as unknown.

Other special cases:
- Series and specials: MET Opera live, Royal Ballet, Berliner Philharmoniker, CineSneak (surprise film, so the title is meaningless), Happy Family Preview, Seniorenkino, Mein erster Kinobesuch, CineLady, CineAnime, Best of Cinema.
- Previews share the main film's `movie` ID (Preview 224594 and Dune 227925 both have movie 27143) and link to it via `relatedShows`.
- Some shows have `showtimes: []`. Skip them.

**Presale visibility** (`showtimeSchedules[]`, or a single `showtimeSchedule`), logic taken from the bundle:
1. Find the first schedule where `startDatetime ≤ t < endDatetime` (null means open-ended).
2. If there is none, or its `datetime ≤ now`, the showtime is **bookable**.
3. Otherwise, if `type` is `hide_showtimes` or `hide_show`, it is **hidden** (the site does not show it).
4. Otherwise it is **unbookable** (shown greyed out).

All showtimes on 28/29.11 were bookable. The hidden ones were "Ice Age" showtimes from 28.01.2027 (presale starts 30.11, 12:00).

## 6. Cinema identifiers (from `/api/cinema/`)

| Cinema | API `id` | `cinemaNumber` (Vista, used in booking URL) | slug / page | Screens |
|---|---|---|---|---|
| **CineStar Berlin - CUBIX am Alexanderplatz** | **3** | 46776 | `/kino-berlin-cubix-am-alexanderplatz` | 348–356 |
| **Kino in der KulturBrauerei - Berlin** | **9** | 39606 | `/berlin-kino-in-der-kulturbrauerei` | 266–273 |
| CineStar Berlin - Tegel | 5 | 37653 | `/kino-berlin-tegel` | – |
| CineStar Berlin - Hellersdorf | 6 | 33898 | `/kino-berlin-hellersdorf` | – |
| (Brandenburg, just outside Berlin) CineStar Wildau | 52 | 38776 | `/kino-wildau` | – |

IDs 3 and 9 were cross-checked against `currentCinemaId` in each cinema's HTML.

## 7. Recommended adapter strategy

**Requests per refresh (today + tomorrow, both cinemas): 2**, sent sequentially at least 1 s apart:
`GET https://www.cinestar.de/api/cinema/3/show/?appVersion=1.6.0` and `.../api/cinema/9/show/?appVersion=1.6.0`.
- Send `Accept-Encoding: gzip` and the project UA. Refreshing faster than every 10 min is pointless (`s-maxage=600`); 30–60 min is enough.
- Optional runtime: call `/api/show/{showId}` only for show IDs not seen before, and cache by show ID for weeks. There were 20 (Cubix) and 22 (KuBra) distinct shows with showtimes today or tomorrow. A cold start therefore means about 42 throttled calls; later refreshes need only a few.
- Cinema metadata (`ticketingLink`, names): hardcode it, or refresh `/api/cinema/` once a day.

Processing:
1. Parse the top-level array.
2. Flatten to showtimes.
3. Parse `datetime` in Europe/Berlin.
4. Keep dates that equal today or tomorrow.
5. Drop showtimes whose visibility is `hidden`.
6. Take the title from `show.title`, genres from `show.genres` (falling back to `subtitle` for movies), the version from showtime `attributes` (rule in §5), and build the booking URL from `systemId`.

**Stale and missing detection:**
- The response must be HTTP 200 with `application/json`, a non-empty array, and every showtime `cinema` equal to the requested ID.
- **Tomorrow**: require at least one `_type:"movie"` showtime on tomorrow's date. 29–36 were seen; fewer than about 5 is suspicious. Otherwise flag tomorrow as missing, not as empty. The risky window is Wednesday, before or after the Tuesday update.
- **Today**: started shows are removed, so a low count late in the day is normal. Never flag today as stale on count alone after about 20:00.
  - Before about 18:00, expect 10 or more showtimes.
  - In any response, if showtimes start more than about 30 min before fetch time, the copy is old. Keep the data but note the `age` header.
- Sanity check: the latest regular (`_type:"movie"`) date should be at least the coming Wednesday.

**Pitfalls:**
- `attributes` can be an object or an array (see §5).
- Zone abbreviations instead of offsets.
- `show.id` is per cinema.
- `showtime.name` is shortened or decorated, so do not use it as the title.
- The `OV` attribute alone does not mean original version (see the Ukrainian dubs).
- Event and festival language tags are unreliable.
- CineSneak titles are placeholders.
- Never request `webticketing3.cinestar.de` (Disallow: /).
- No cookies or JS challenge are needed today. If an HTML or 403 response ever appears instead of JSON, stop and report.

## 8. Saved samples (`research/samples/cinestar/`, raw and untrimmed)

| File | Content |
|---|---|
| `api_cinema_3_show.json` (+`.headers.txt`) | **Fixture**: full `/api/cinema/3/show/?appVersion=1.6.0` (Cubix), fetched 22:38 |
| `api_cinema_9_show.json` (+`.headers.txt`) | **Fixture**: full `/api/cinema/9/show/?appVersion=1.6.0` (KulturBrauerei), fetched 22:39 |
| `api_cinema_9_show_noAppVersion_cached-older.json` (+headers) | Same endpoint without `appVersion`; CDN copy with `age: 1104` that still contains the started 22:20 show (stale-detection fixture) |
| `api_cinema_list.json` (+headers) | `/api/cinema/`: all 42 cinemas |
| `api_show_228168.json` / `api_show_230253.json` | `/api/show/{id}` with `duration`: Cubix "Tribute von Panem" / KuBra "Wie verhext" |
| `api_show_229902_event.json` | `/api/show/{id}` for an event (Cubix, ukr. OmeU, `duration` 91, `eventType`) |
| `api_movie_29958.json` | `/api/movie/29958/` (film master data, `ovTitle`, `duration`) |
| `api_attribute.json`, `api_attribute_group.json`, `api_showtime_group.json` | Attribute label tables |
| `cubix_page.html` (+headers), `kulturbrauerei_page.html` | Cinema HTML pages, evidence that the HTML has no showtimes |
| `js/app.5c1efd15607c12818244.js` | Frontend bundle (reference for API paths and logic; not a fixture, do not execute) |
| `legal/nutzungsbedingungen.html`, `legal/agb.html`, `legal/impressum.html` | Terms pages as fetched |
| `robots_www.cinestar.de.txt` (+headers), `robots_webticketing3.cinestar.de.txt` | robots.txt files |
