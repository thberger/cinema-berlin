# Source research: uci-kinowelt.de (UCI Kinowelt)

Researched Sat 2026-11-28, ~22:37–22:42 Europe/Berlin, plain `curl` with
UA `cinema-berlin-research/0.1 (personal non-commercial showtime research)`, 17 requests total.

**Verdict: usable with caveats.** No JSON API exists for showtimes. One server-rendered HTML page
per cinema (`/kinoprogramm/{slug}/{siteId}/list`) contains the whole program with clean `data-*`
attributes on every performance. Caveats: you have to parse HTML; showtimes that have already
started are dropped from the page; the ToS only allow non-commercial personal use.

## 1. Delivery mechanism

- **Server-rendered HTML** (Pimcore CMS, `pimcore_area_*` classes) behind a **Cloudflare CDN cache**.
  Response headers: `server: cloudflare`, `cf-cache-status: HIT`,
  `cdn-cache-control: public, stale-if-error=21600, max-age=900` (15 min shared cache), plus `age` and `last-modified`.
- Every performance is an `<a class="badge badge-performance …">` with `data-date`, `data-time`, `data-version`, etc.
  The filters (date, version, time) run **client-side** (`uci-kinowelt.js` hides elements by reading those
  attributes). The `?date=`/`?version=` query params are only written by JS through `history.replaceState`.
- **No schedule JSON.** Evidence: `uci-kinowelt.js` makes exactly one `fetch()`, to
  `/snippets/film-slider/{filmId}/{siteId}`, which returns an HTML fragment. The React bundle
  `/dist-react/assets/main-*.js` only does login/OAuth (`/oauth2/token`, `/gateway/auth/customer`, `/dist-react/envVars.json`).
- Embedded JSON in every page (useful only for discovery):
  - `<script id="cinema-list" type="application/json">`: `[{"site_id":82,"slug":"berlin-east-side-gallery"},…]` (all 21 cinemas)
  - `<script id="cinema-aware">`: `{"route":"/kinoprogramm/{cinemaSlug}/{siteId}/{viewType}","defaultParams":{"viewType":"poster"}}`
  - `<script id="movie-search-data">`: all films (`title`, `url`, `poster`), no showtimes.
- View types: `poster` (the default; full program, but a grid-plus-detail markup), `list` ("Vorstellungsansicht";
  full program, one block per film → **use this**), `day` ("Tagesansicht"; only "Heute nach 18 Uhr" with times,
  "Morgen" without times → unusable).

## 2. Endpoints

| Purpose | URL | Notes |
|---|---|---|
| **Full program, one cinema (primary)** | `https://www.uci-kinowelt.de/kinoprogramm/berlin-east-side-gallery/82/list` | ~1.27 MB HTML, ~108 KB gzip; no pagination; no params |
| Poster view (same data) | `…/kinoprogramm/berlin-east-side-gallery` (= `/82/poster`) | different markup, skip |
| Per-film fragment (optional) | `https://www.uci-kinowelt.de/snippets/film-slider/{filmId}/82` | HTML fragment of one film's performances |
| Film detail (optional enrichment) | `https://www.uci-kinowelt.de/film/{slug}/{filmId}/berlin-east-side-gallery/82` | metas `uci:filmTitle`, `uci:filmId`, `uci:filmGenre`; also contains a "tonight" slider of **other** films → filter by `data-tracking-film-id` |
| Cinema address | `https://www.uci-kinowelt.de/kinoinformation/berlin-east-side-gallery` | |

No auth, keys, cookies or special headers are needed. A plain GET with our UA returned 200 every time, with no challenge.

```bash
curl -sS --compressed \
  -A 'cinema-berlin-research/0.1 (personal non-commercial showtime research)' \
  'https://www.uci-kinowelt.de/kinoprogramm/berlin-east-side-gallery/82/list'
```

Trimmed response (list view; one block per film, `data-schedule-filter-item` = container ID):
```html
<meta property="uci:cinema" content="East Side Gallery | Luxe">
<meta property="uci:cinemaId" content="82">
<input id="fp-datum-0" class="form-check-input" type="checkbox" value="= 20261128" data-filter-type="date" />
<label for="fp-datum-0" aria-label="28.11.2026">Heute</label>   <!-- fp-datum-1 = "= 20261129" / Morgen -->
<div data-schedule-filter-item="536126">
 <div data-film-container tabindex="-1" data-google-tracking="" data-playweek="2" data-film-id="536126">
  <h2 class="film-container__description__text__eventtitle">
   <a href="/film/die-tribute-von-panem-sunrise-on-the-reaping/413041/berlin-east-side-gallery/82">Die Tribute von Panem - Sunrise on the Reaping</a></h2>
  <ul class="film-info infolist"><li>2. Spielwoche</li><li>159min</li><li>Action,      Science-Fiction   </li></ul>
  <img src="/assets/img/uci-kinowelt/age-ratings/FSK_12.svg" alt="FSK 12" …>
  <th class="day"><abbr title="Sonntag">So</abbr><span>29. Nov</span></th>
  <a href="https://buchung.uci-kinowelt.de/?perf_id=1F602000023ZIQERCX&amp;site_id=82"
     class="badge badge-performance attribute attribute-screenx attribute-ov attribute-465 "
     data-time="16:45" data-date="20261129" data-version="screenx|ov|2d|465" data-special=""
     data-tracking-time="16:45" data-tracking-date="2026-11-29" data-tracking-auditorium="Kino 04 ScreenX"
     data-tracking-location="Berlin - East Side Gallery | Luxe" data-tracking-film-id="413041">
    <span>16:45</span><span class="performance-badge__subtext">OV</span></a>
```

## 3. robots.txt and terms

- `https://www.uci-kinowelt.de/robots.txt` (200) contains just `User-agent: *` / `Disallow:` (empty), so **everything is allowed**.
  No `<meta name="robots">` and no `X-Robots-Tag` on the program pages.
- `https://buchung.uci-kinowelt.de/robots.txt` returned **403 with a Cloudflare challenge page** ("Einen Moment bitte...").
  The booking host is bot-protected. We only *link* to it and must never fetch it.
- "Allg. Nutzungsbedingungen" (`/nutzungsbedingungen`, © 2009): browsing is invited. Downloading material is allowed
  "zur nicht-kommerziellen persönlichen Verwendung", provided copyright notices are kept. Distributing, modifying,
  re-publishing or using the content for public or commercial purposes needs UCI's written permission. There is
  **no clause on automated access, robots or scraping**. Images and trademarks are protected.
  So a personal service is fine, but we should not re-publish UCI texts or posters publicly.
- Impressum: United Cinemas International Multiplex GmbH, Bochum (HRB 3657).

## 4. Freshness (observed 2026-11-28 ~22:38)

- The list view runs from **today, from render time onwards**, through **2027-06-01** (presales). The regular week
  is fully present through **Wed 02.12**. Thu 03.12 has 0 performances (the new program week starting Thursday is
  not published yet), and from 04.12 on there are only presales and events.
- **Today 28.11: present, but only the remaining shows.** Performances are dropped once they have started at
  render time. The list was rendered at 22:23:57 (`last-modified`) and still showed a 22:30 show. The poster view,
  rendered 22:33:38, no longer did. Because of the 15-min CDN cache, a show that started up to ~15 min ago can still appear.
- **Tomorrow 29.11: complete** (11:00–21:00).
- Performances for 28.11 / 29.11: East Side Gallery 8 / 56, Gropius Passagen 4 / 24, Am Eastgate 7 / 32.
- Not verified: on Wednesdays, "tomorrow" (Thursday) may be empty until the new week is published.

## 5. Fields and mapping (list view)

| Field | Source | Raw format / examples |
|---|---|---|
| Film title | `h2.film-container__description__text__eventtitle > a` text | German release title, HTML entities (`Webber&#039;s`, `Tabaluga &amp; Leo`). No version markers in titles |
| Film ID | URL path `/film/{slug}/{filmId}/…` = `data-tracking-film-id` | `413041` (matched for every performance in all 3 files) |
| Container ID | `data-schedule-filter-item` = `data-film-container[data-film-id]` | `536126`, same across cinemas. **≠ film ID**, don't mix them up |
| Start | `data-date` + `data-time` (also `data-tracking-date` ISO) | `20261129` + `16:45`. **Local Europe/Berlin wall-clock time, no offset/UTC anywhere.** After-midnight shows use the calendar date (`00:01` → `20261216`, under row "Mi 16. Dez") |
| Version / format | `data-version`, split on `\|`, **unordered set** | `2d`, `3d`, `ov`, `omu`, `omeu`, `imax`, `isens` (iSense), `screenx`, numeric codes. Filter UI also lists `xl` and `buttkicker` (not seen in data) |
| Language label | `span.performance-badge__subtext` | exactly `OV`, `OmU`, `OmeU`. No token means German version |
| Extra language info | numeric codes | `578` "Tamilisch mit englischen Untertiteln", `660` "Malayalam mit englischen Untertiteln", `438` "Türkische Originalversion mit dt. UT" (Gropius, together with `omu`) |
| Legend texts | `legend__right-label` / `-description` | `OV:` "Filmvorstellung in Originalsprache"; `OmU:` "…in Originalsprache mit Untertiteln"; `OmeU:` "in Originalsprache mit englischen Untertiteln" |
| Genres | 3rd `li` in `ul.film-info` (comma-separated, lots of whitespace) | `Action, Science-Fiction`, `Horrorfilm, Thriller, Science-Fiction`, `Live`, `Ballett`, `Musical`. First item = primary. Film page meta `uci:filmGenre`="Komödie, Krimi" |
| Runtime | `li` matching `^\d+min$` | `159min`. Missing for events, sneaks and some new films |
| Play week | `data-playweek` + `li` | `2` / `2. Spielwoche`; `Neu` (pw 0 or 1); pw `0` also for events/previews |
| FSK | `img[alt]` in `.age-rating-info` | seen: `FSK 0`, `FSK 6`, `FSK 12`, `FSK 16`, `FSK noch nicht bekannt` |
| Auditorium | `data-tracking-auditorium` | `Kino 01 IMAX`, `Kino 02 iSense`, `Kino 04 ScreenX`, `Kino 03` |
| Cinema | `meta uci:cinemaId`, `data-tracking-location`, `site_id` in booking URL | `82`, `Berlin - East Side Gallery \| Luxe` |
| Booking URL / perf key | `a[href]` (unescape `&amp;`) | `https://buchung.uci-kinowelt.de/?perf_id=1F602000023ZIQERCX&site_id=82`. `perf_id` (18 chars) works as a unique key |
| `data-special` | always `""` in all samples | ignore |

The numeric attribute codes come from the per-film legend. Labels sit in `div.attribute-badge[data-attribute-badge]`,
`div.badge-release[data-attribute-id]` or `.legend__text-attributes span[data-attribute-id]`:
`619` Sonderveranstaltung, `289` UCI Events, `120` Live, `490` Special, `503` Midnight Movie präsentiert,
`611` Pride Night, `605` BEST of CINEMA, `689` Frühstückskino, `191` Familienkino, `638` UCI KINDERKINO,
`370` Kino Café, `222` Dokumentation, `706` INFINITY VISION (format), `465` GRETA APP (audio description),
`545` "50% Rabatt für movie points Sammler", `674` "175 extra movie points", `675` "STARKES KINO - made in Germany".
Build the code map dynamically from each page's legends.
The legend badges are the union over all of a film's performances, so use the per-performance `data-version` for flags.

Special events and previews: there is no dedicated "preview" flag. The sneak preview is the film titled
`Überraschungspremiere` (film ID `78373`, no genre/runtime). Events carry `619`/`289` (e.g. Royal Ballet, Parkway Drive,
Starlight Express), and live broadcasts also carry `120`. Family previews only show up through `191` or the news teasers.
Midnight premieres look like `Avengers: Doomsday` at 00:01 on 16.12.

## 6. Identifiers (Berlin)

| Cinema (site name) | Slug | **site_id (use this)** | nav `data-cinema-id` | `meta uci:cinema` | Notes |
|---|---|---|---|---|---|
| **UCI Luxe Mercedes Platz** = "Berlin - East Side Gallery \| Luxe" | `berlin-east-side-gallery` | **82** | 443 | `East Side Gallery \| Luxe` | Mildred-Harnack-Straße 13, 10243 Berlin; tooltip says "UCI Luxe Mercedes Platz"; 14 screens incl. IMAX, iSense, ScreenX |
| Berlin - Gropius Passagen \| Luxe | `berlin-gropius-passagen` | 43 | 444 | `Gropius Passagen \| Luxe` | Neukölln |
| Berlin - Am Eastgate (Marzahn) | `berlin-am-eastgate` | 44 | 442 | `Am Eastgate  (Marzahn)` (double space) | Marzahn |
| Potsdam \| Luxe (not Berlin) | `potsdam` | 59 | 445 | – | in nav group "Berlin/Potsdam" |

Colosseum and Friedrichshain (Landsberger Allee) no longer appear in the site's cinema list of 21 locations.
The `site_id` is used in URLs, the booking `site_id=` parameter, `uci:cinemaId` and the trailer player. The 44x IDs are only nav/CMS IDs.

## 7. Recommended adapter strategy

- **Requests per refresh: 1 per cinema.** `GET https://www.uci-kinowelt.de/kinoprogramm/{slug}/{siteId}/list`
  (82, optionally 43 and 44). That's 1–3 requests, 1 s apart. Refreshing more often than every 15 min is pointless (CDN `max-age=900`).
- Headers: our UA, `Accept: text/html`, `Accept-Encoding: gzip`. **Send no cookies** and don't persist `__cf_bm`.
  The responses carry `Vary: Cookie`, so sending cookies could bypass the CDN cache. **Don't add cache-busting query params.**
- Parsing (jsoup in Kotlin): split on `div[data-schedule-filter-item]`. Read the title from the `h2…eventtitle a` text
  (jsoup unescapes it), the film ID from the href path segment, and each `a.badge-performance`'s `data-*` attributes.
  Combine `LocalDate.parse(data-date, yyyyMMdd)` and `LocalTime.parse(data-time)` into `ZonedDateTime` with `Europe/Berlin`.
  Treat language as `ov`→OV, `omu`→OmU, `omeu`→OmeU, otherwise German.
  Use `perf_id` as the dedupe key and keep only `data-date ∈ {today, tomorrow}`.
- Stale and wrong-page detection:
  1. HTTP 200 and `content-type: text/html; charset=UTF-8`, not a Cloudflare challenge (title "Einen Moment bitte...").
  2. `meta[property=uci:cinemaId]` equals the requested siteId.
  3. `#fp-datum-0` value is `= {today yyyyMMdd}` with label `Heute`, and `#fp-datum-1` is `= {tomorrow}`/`Morgen`.
     This proves the page was rendered today.
  4. There's at least one performance with `data-date == tomorrow`. Before ~20:00, also expect at least one for today.
     Late in the evening, 0 for today is legitimate.
  5. The `last-modified`/`age` headers are no older than ~20 min.
- Pitfalls:
  - The server sends `cache-control: public, max-age=31536000` (1 year!). **Do not enable Ktor's `HttpCache`** or anything
    else that honours it, or the program will freeze.
  - Past shows vanish at render time. If you need the whole day, fetch early. Shows that started up to 15 min
    ago can still appear, so filter by start time yourself if wanted.
  - The container `data-film-id` is not the film ID. The film detail page contains other films' "tonight" performances.
  - Titles contain HTML entities. The file has mixed CRLF/LF line endings. It is UTF-8 with literal umlauts.
  - `data-version` token order varies (`2d|isens|ov|465` vs `screenx|ov|2d|465`). Unknown numeric codes will appear, so map them via the legends.
  - The "Events" filter in the UI is non-functional (JS reads `data-event`, which never appears) and `data-special` is empty.
    Don't rely on either.
  - The `buchung.uci-kinowelt.de` booking host is behind a Cloudflare challenge (403). Never fetch it.
  - The response size is ~1.3 MB uncompressed, so stream or limit the body size generously (≥ 4 MB).

## 8. Saved samples (`research/samples/uci/`, raw and untrimmed, each with a `.headers` file)

| File | Content |
|---|---|
| `robots.txt` | www robots.txt (allow all) |
| `kinoprogramm-berlin-east-side-gallery-82-list.html` | **Primary fixture**: list view, site 82, rendered 22:23:57; 28.11 = 8 performances (incl. a 22:30 show), 29.11 = 56; 72 film blocks; up to 2027-06-01 |
| `kinoprogramm-berlin-gropius-passagen-43-list.html` | list view, site 43 (44 films, 28.11 = 4, 29.11 = 24, has `omu\|2d\|438`) |
| `kinoprogramm-berlin-am-eastgate-44-list.html` | list view, site 44 (28.11 = 7, 29.11 = 32) |
| `kinoprogramm-berlin-east-side-gallery.html` | default poster view, site 82, rendered 22:33:38 (7 performances today; shows the started-show cutoff) |
| `kinoprogramm-berlin-east-side-gallery-82-day.html` | day view (tonight slider only, "Morgen" without times) |
| `snippet-film-slider-423451-82.html` | `/snippets/film-slider/{filmId}/{siteId}` HTML fragment |
| `film-423451-berlin-east-side-gallery-82.html` | film detail page (metas `uci:film*`, tonight slider of other films) |
| `kinoprogramm.html`, `home.html` | program overview (all slugs) and homepage (nav `data-cinema-id`s) |
| `kinoinformation.html`, `kinoinformation-berlin-east-side-gallery.html` | cinema info index and the site-82 address page |
| `nutzungsbedingungen.html`, `impressum.html` | terms of use and Impressum |
| `buchung-robots-403-cloudflare-challenge.html` | 403 challenge from the booking host's robots.txt |
| `js/uci-kinowelt.js`, `js/main-react.js` | JS bundles (evidence for client-side filtering, no schedule API) |
