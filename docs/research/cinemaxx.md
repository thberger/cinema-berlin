# Source research: cinemaxx.de (CinemaxX Berlin, Potsdamer Platz)

Researched Sat 2026-11-28, 22:37–22:45 Europe/Berlin, with ~30 requests in total and at most 1 request/s.
UA: `cinema-berlin-research/0.1 (personal non-commercial showtime research)`.
**Verdict: usable with caveats.** There is a same-origin JSON API (the site's own Next.js proxy to Vue/Vista "microservices"). It needs an anonymous guest token, which costs one POST and comes back as cookies.

## 1. Delivery mechanism

- Program page `https://www.cinemaxx.de/kinoprogramm/berlin/jetzt-im-kino` is a Next.js + Sitecore JSS app (`x-powered-by: Next.js`, `<script id="__NEXT_DATA__">`).
  `__NEXT_DATA__` holds only CMS/layout data, including the cinema (`props.pageProps.layoutData.sitecore.context.cinema.cinemaId.value = "1107"`).
  `componentProps` is `{}`, and there are **no showtimes in the HTML**.
- Showtimes load client-side through XHR. The bundle `_next/static/chunks/pages/_app-*.js` has `baseUrl="/showings"` and `endpoints.getFilms="/showings/cinemas/{cinemaId}/films"`. It prefixes every call with `https://www.cinemaxx.de` + `/api/microservice`, uses `credentials:"include"`, and sends header `Content-Type: application/json`.
  The chunk `1793-*.js` (ShowingListing) calls it with `{showingDate, minEmbargoLevel: Level3 (=3), includesSession: true, includeSessionAttributes: true}` when a specific date is selected.
- Auth: the proxy answers **401 with an empty body** unless it gets the guest-token cookies. These cookies are set by `POST /api/microservice/auth/token` (no body). Every HTML page response also sets them.
  I verified that `microservicesToken` + `microservicesRefreshToken` are enough. `microservicesToken` alone gives 401. Cloudflare cookies (`__cf_bm`, `__cflb`) are not needed.
  **Changed on 2026-11-29:** the token response now also sets `refreshTokenExpirationTime`, and the proxy answers 401 unless `accessTokenExpirationTime` and `refreshTokenExpirationTime` come back too (checked by hand: the two tokens alone 401, tokens + both expiry cookies 200, Cloudflare cookies still not needed). The adapter therefore sends back every cookie of the token response except `__cf*`.
- There is no API key and no Bearer header. (The bundle mentions `MICROSERVICE_API_KEY`, but that is only for the server-side path.)

## 2. Endpoints (all on `https://www.cinemaxx.de`, JSON, UTF-8, gzip)

| # | Method + path | Purpose |
|---|---|---|
| A | `POST /api/microservice/auth/token` | Gets the anonymous guest token. Body: `{"result":{"accessToken":null,...},"responseCode":0}`. The tokens arrive only as `Set-Cookie` (HttpOnly). |
| B | `GET /api/microservice/showings/cinemas/{cinemaId}/films?showingDate=YYYY-MM-DD&minEmbargoLevel=3&includesSession=true&includeSessionAttributes=true` | **Main endpoint.** All films with sessions for one date. |
| C | `GET /api/microservice/showings/showingDates?cinemaId=1107` | Dates that have showings (freshness check). |
| D | `GET /api/layout/static` | CMS layout. Contains the cinema chooser list (name→ID) for all 30 German cinemas. |

Leaving out `showingDate` in B returns **all** future dates (579 KB, 430 sessions, through 2027-06). One per-date call is much lighter (154 KB).
There is no pagination: B returns all films for that date in one `result` array. Envelope: `{"result":[...],"responseCode":0,"errorMessage":null}`.
A date without a program returns `{"result":[],"responseCode":0,"errorMessage":null}` (seen for 2026-12-03).

```bash
UA='cinema-berlin-research/0.1 (personal non-commercial showtime research)'
curl -sS --compressed -A "$UA" -c jar.txt -X POST -H 'Accept: application/json' \
  https://www.cinemaxx.de/api/microservice/auth/token
curl -sS --compressed -A "$UA" -b jar.txt -H 'Accept: application/json' \
  'https://www.cinemaxx.de/api/microservice/showings/cinemas/1107/films?showingDate=2026-11-29&minEmbargoLevel=3&includesSession=true&includeSessionAttributes=true'
curl -sS --compressed -A "$UA" -b jar.txt -H 'Accept: application/json' \
  'https://www.cinemaxx.de/api/microservice/showings/showingDates?cinemaId=1107'
```

Response B, trimmed (one film, one session, attribute objects shortened):
```json
{"result":[{"filmId":"HO00001711","filmTitle":"Ramayana: Rise of a Legend","originalTitle":"Ramayana",
  "runningTime":0,"isDurationUnknown":true,"genres":["Drama","Action","Adventure"],
  "certificate":{"name":"FSK 12",...},"releaseDate":"2026-11-05T00:00:00","filmStatus":1,
  "filmUrl":"https://www.cinemaxx.de/film/ramayana-rise-of-a-legend","director":"Nitesh Tiwari",
  "movieXchangeCode":"9c80e019-...","showingInCinemas":["1107","1431",...],
  "filmAttributes":[{"name":"Community Screening","value":"Community Screening","attributeType":"Movie",...}],
  "showingGroups":[{"date":"2026-11-29T00:00:00","datePrefix":"Morgen","pricingTypes":[],"sessions":[
    {"sessionId":"97876","bookingUrl":"/buchtickets/zusammenfassung/1107/HO00001711/97876",
     "startTime":"2026-11-29T12:10:00","endTime":"2026-11-29T15:50:00",
     "showTimeWithTimeZone":"2026-11-29T12:10:00+01:00","duration":0,"screenName":"Kino 11",
     "formattedPrice":"14,99 €","isSoldOut":false,"isBookingAvailable":true,"bookingAvailability":0,
     "isMidnightSession":false,
     "attributes":[{"name":"Deutsch","shortName":"","value":"german","attributeType":"Language"},
                   {"name":"Original mit Untertiteln","shortName":"OmU","value":"om-u","attributeType":"Session"},
                   {"name":"Single Seat","value":"single-seat","attributeType":"Session"}, ...]}]}]}],
 "responseCode":0,"errorMessage":null}
```
Response C item: `{"showingDate":"2026-11-29T00:00:00","hasShowings":true,"datePrefix":"Morgen","isTentativeScheduleDate":false,"dateString":"So 29 Nov. 2026"}`.

## 3. robots.txt and terms

`https://www.cinemaxx.de/robots.txt` (`User-agent: *`) disallows `/order/`, `/buchtickets/`, `/login/anmelden`, `/login/reset-password`, `/login/social-confirmation`, `/404`, `/mein-konto` (+ sub-paths). It lists `Sitemap: https://www.cinemaxx.de/sitemap.xml`.
`/api/`, `/kinoprogramm/`, `/film/` and `/_next/` are **not** disallowed. No separate API host is used: everything goes through www.cinemaxx.de. (`api-int.cinemaxx.de` only appears in the bundle, for subscription/reward. I never contacted it.)
The session `bookingUrl` (`/buchtickets/...`) **is disallowed**. Use it only as an outbound link and never fetch it.

Terms: the AGB (`/rechtliches/agb`) covers the shop, tickets and cinema visits. It has no clause on automated access, scraping or website use.
The Impressum (`/rechtliches/impressum`, operator CinemaxX Entertainment GmbH & Co. KG, Hamburg) says all content is copyright-protected, and it is not to be used "ohne das Einverständnis des jeweiligen Rechteinhabers".
It also names Publyc Germany GmbH as the text/photo source. So: use factual data (titles, times, attributes) only. Do not republish synopses or posters.

## 4. Freshness (observed 2026-11-28 ~22:40)

- C listed 40 dates: **2026-11-28 ("Heute") and 2026-11-29 ("Morgen") both have `hasShowings:true`**. The rest are 11-30, 12-01, 12-02, then gaps (12-03 is missing, because the new cinema week starts Thursday), with sparse presale dates up to 2027-06-20.
  The full regular program therefore covers today plus about 4 days (until Wednesday). Later dates are only special events and presales.
- 29.11: 32 films / 84 sessions (10:00–23:00), complete.
- 28.11: only 8 films / 11 sessions (22:30–23:00). **Sessions that have already started drop out of the API shortly after start.** I saw them still listed 8–11 min after start; the exact cutoff is unknown.
  A late-evening refresh therefore shows only the rest of today, never the full day.
- Caching: `cache-control: public, max-age=60` behind Cloudflare. I saw `cf-cache-status: HIT` with `age: 629`, meaning edge copies can be more than 10 min old.

## 5. Fields and mapping (response B)

| Target | Source | Notes |
|---|---|---|
| Film ID | `filmId` | Vista "HO" code, e.g. `HO00001675`. Cross-cinema: `movieXchangeCode`, `crossCountryMovieXchangeId` (UUIDs). |
| Title | `filmTitle` (German title) | `originalTitle` is often `""`. Titles can have **trailing spaces** (`"Die Tribute von Panem – Sunrise on the Reaping "`), so trim them. |
| Start | `showTimeWithTimeZone` | ISO-8601 with offset, e.g. `2026-11-29T12:10:00+01:00` (→ `OffsetDateTime`). `startTime`/`endTime` are local time with no offset. `endTime` includes ads. |
| Runtime | `runningTime` (min), `session.duration` | `0` with `isDurationUnknown:true` when unknown. |
| Genres | `genres` (string array, no primary/secondary split) | Seen: `Drama, Action, Adventure, Animation, Fantasy, Thriller, Komödie, Horror, Dokumenation` (sic), `Music, Music (K-Pop), Sports, MET`. Mixed DE/EN. |
| Rating | `certificate.name` | `FSK 0/6/12/16/18`, `tbc` |
| Cinema | path param / `showingInCinemas` | `"1107"` |
| Screen | `screenName` | `Kino 01`…`Kino 19`, `EPIC` |
| Booking URL | `"https://www.cinemaxx.de" + bookingUrl` | `/buchtickets/zusammenfassung/{cinemaId}/{filmId}/{sessionId}` (robots-disallowed: link only) |
| Film page | `filmUrl` (absolute) | Cinema-specific: `/kinoprogramm/berlin/film/{slug}` |
| Status | `isSoldOut`, `isBookingAvailable`, `bookingAvailability` | Bundle enum: 0 = Available, 1 = SoldOut, 2 = WheelchairOnly. `filmStatus`: 1 = NowShowing, 2 = NowBooking (presale). |

Session `attributes[]` hold `{name, shortName, value, attributeType}`. Match on `value` (exact raw strings below, as `value` / `shortName` / `name`).
The film-level `sessionAttributes[]` is the union over all dates, so use the per-session list instead.
- **Language** (`attributeType:"Language"`): `german` / "" / Deutsch, `english` / Englisch / Englisch, `englische-untertitel` / engl. UT / Englische Untertitel.
  Original languages: `arabisch`, `hindi`, `malayalam`, `polnisch`, `tamil`, `telugu` (name `Sprache X`).
  Combinations seen on 29.11: `[german]` 59, `[english]` 13, `[englische-untertitel, <lang>]` 12.
- **Session**: `om-u` / OmU / Original mit Untertiteln, `epic` / "" / EPIC, `hdr` / HDR by Barco, `atmos` / Dolby Atmos, `größte-leinwand` / Größte Leinwand (trailing space in name), `premiere` / Preview / Premiere, `starbesuch`, `schul-so-vo`, `single-seat` (on every session, so ignore it).
- **Session_Special**: `3d` / 3D / Maxximum 3D, `infinity-vision` / Infinity Vision, `family-preview` / Family PRV, `sneak-preview` / Sneak / Sneak Preview.
- **Movie** (also in `filmAttributes`): `Community Screening` (mixed case, with a space), `Specials`, `oper`, `musik`, `filmklassiker`, `family-and-kids`.
- There is no literal `OV`/`OmeU`/`IMAX`/`4DX`/`Dolby Cinema` attribute at 1107. Suggested mapping:
  - `english` without subtitles → OV (English)
  - `englische-untertitel` + `Sprache X` → OmeU
  - `om-u` → OmU
  - `german` → German version
- Inconsistency: *Ramayana* carries both `german` and `om-u`. Let `om-u` win and flag the case.
- Sneaks are separate pseudo-films, `Sneak` (HO00000033, `german`) and `Sneak OV` (HO00000038, `english`), both with `sneak-preview` and `runningTime:0`.
  Other events are marked by Movie attributes (`oper`: e.g. "RBO Kino Saison 2026-27: Manon"). Presales have `filmStatus:2`.
- **Midnight pitfall:** sessions after midnight belong to the *previous* day's group. *Avengers: Doomsday* starts `2026-12-16T00:01:00+01:00` in group `date:"2026-12-15"`, yet `isMidnightSession` is `false`.
  So derive the calendar day from `showTimeWithTimeZone`, not from `showingGroups[].date`.
- Text fields may contain HTML entities (`description: "Unsere gr&ouml;&szlig;te Leinwand..."`), so unescape them. The price is `"14,99 €"` (ASCII space + U+20AC).

## 6. Identifiers

| Cinema | cinemaId | Sitecore item | Slug / page | Address |
|---|---|---|---|---|
| CinemaxX Berlin (Potsdamer Platz) | **1107** | `91E7241B3F644D3CAA13F17EAC3915F4` | `/kinoprogramm/berlin/jetzt-im-kino` | Potsdamer Straße 5, 10785 Berlin (52.5086, 13.3738) |

This is the **only Berlin CinemaxX**: the sitemap has only `kinoprogramm/berlin`, and the cinema list in `/api/layout/static` has 30 cinemas, of which only "Berlin" = 1107 is in Berlin.
Other IDs for reference: Essen 1431, München 1801, Magdeburg 1391, Hamburg-Dammtor 1206, Offenbach 1631, Dresden 1011, Halle 1061.

## 7. Recommended adapter strategy

Per refresh (3 requests, `sleep ≥1 s` between them):
1. `POST /api/microservice/auth/token` and keep the cookies `microservicesToken` + `microservicesRefreshToken`.
   The access JWT is valid for 12 h (`exp−nbf = 43200`) and the refresh token for 7 days. The token can be reused within its lifetime, or simply fetched again on each refresh.
   On any `401` (empty body), fetch a new token once and retry.
2. `GET` endpoint B for `showingDate=<today Europe/Berlin>`.
3. `GET` endpoint B for `showingDate=<tomorrow>`.
   Optional: C for an explicit date check. Do not use the no-date variant (4× the payload).

Validation / stale detection:
- `responseCode == 0` and `errorMessage == null`.
- Every `showingGroups[].date[0..10]` must equal the requested date.
- Each session's `showTimeWithTimeZone` date must be the requested date, or the next day for after-midnight sessions. Reassign those to their real calendar day.
- An empty `result` for tomorrow (or C showing `hasShowings:false` / a missing date) means "not published yet", not "no showings". Keep the previous data and mark it as stale.
- A thin "today" result late in the day is expected, because started sessions drop out. Do not treat it as an error.
  To keep the full day, merge with earlier fetches (key: `sessionId`).
- Record `Age`/`Date` headers. Edge copies can be more than 10 min old despite `max-age=60`.

Pitfalls:
- Cloudflare sits in front (`server: cloudflare`, sets `__cf_bm`). No challenge or CAPTCHA was seen with plain curl and the custom UA, but bot management could tighten later. Do not try to bypass it: back off and alert instead.
- Send `Accept: application/json`, gzip support, and the honest UA. Cookies are HttpOnly, so use a Ktor cookie storage or set the `Cookie` header manually.
- `/buchtickets/*` links are robots-disallowed. Expose them as links and never fetch them.
- Attribute `value` casing and spacing is inconsistent (`Community Screening`, `Specials`, `größte-leinwand`) and includes non-ASCII. Match exact strings, case-insensitive.
- Title trailing whitespace, HTML entities, `runningTime:0`, and `originalTitle:""`.

## 8. Saved samples (`research/samples/cinemaxx/`, raw and untrimmed; `*.headers.txt` = response headers)

| File | Content |
|---|---|
| `robots.txt` | robots.txt as fetched |
| `sitemap.xml` | Full sitemap (30 cinema program pages, film pages) |
| `berlin-jetzt-im-kino.html` | Program page HTML. Its `__NEXT_DATA__` has cinemaId 1107 and no showtimes. Its headers include the Set-Cookie of the guest token. |
| `auth-token-response.json` | Response A (body only; the tokens are in the headers file as anonymous guest JWTs, expired by 2026-12-05) |
| `films-1107-2026-11-28.json` | **B, today** (late evening: 8 films / 11 sessions) |
| `films-1107-2026-11-29.json` | **B, tomorrow** (32 films / 84 sessions): main fixture |
| `films-1107-2026-12-03-empty.json` | B for an unpublished date → `result:[]` |
| `films-1107-nodate.json` | B without `showingDate` (all dates; contains the after-midnight Avengers sessions, Sneak, Sneak OV, `premiere`, `infinity-vision`) |
| `films-1107-401-no-cookie.headers.txt` | Headers of the 401 response to B without cookies (empty body) |
| `showingDates-1107.json` | **C**: 40 dates, 2026-11-28 … 2027-06-20 |
| `layout-static.json` | D: CMS layout incl. cinema chooser (30 name→ID pairs) |
| `agb.html`, `impressum.html` | Terms / imprint pages (for the ToS summary) |
