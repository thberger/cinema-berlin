# Source research: berlin.de/kino (fallback for cinemas without a chain source)

Researched Sat 2026-11-28, ~22:37 to 22:50 Europe/Berlin, with 33 HTTP requests (curl, identifying UA, 2 to 3 s apart).
**Verdict: usable, with caveats.** It is static, server-rendered HTML (UTF-8) with one page per cinema, and the paths we need are allowed by robots.txt.
Caveats: there is no feed or API, and the per-date overview (`trefferliste.php`) is disallowed. The data only reaches the end of the current film week (Wednesday), and completeness was only cross-checked for one cinema.

## 1. Delivery mechanism
- **Static HTML.** All showtimes are in the initial response. Each film is an accordion `<li>`; its panel is in the markup with `style="display: none"` and is only toggled by JS. The cinema and film pages have no `ld+json`, embedded JSON or XHR/fetch endpoints.
- **Feeds:** `/kino/_bin/rss.php` is RSS 2.0, but it only lists the week's *Neustarts* (17 items: title, `filmdetail.php/<id>`, synopsis, image) and **contains no showtimes**. It is also served as `text/html`. `/kino/index.rss` and `/kino/rubric.rss` are editorial (not fetched). There is no iCal.
- **Overview pages:** the search form (`/kino/_bin/index.php`) has `kino`, `datum`, `genre`, `stadtteil`, `ovomu` and `freitext` fields. It submits to `/kino/_bin/trefferliste.php`, which is **disallowed** in robots.txt, so we must not use it. `azfilm.php` (an A-Z list of films) has no times, and `azkino.php` is covered by the other agent. **There is no allowed overview that needs fewer requests than one per cinema.** The film page (`filmdetail.php`) is the inverse view (all cinemas for one film), so it does not help either.

## 2. Endpoints, encoding, structure
| Purpose | URL | Notes |
|---|---|---|
| Cinema program | `GET https://www.berlin.de/kino/_bin/kinodetail.php/<KinoID>` | 200. It contains **all listed days** (today up to the end of the film week). |
| Film details | `GET https://www.berlin.de/kino/_bin/filmdetail.php/<FilmID>/` | Links use a trailing slash; the form without it is also linked. |
| Unknown or removed cinema | `kinodetail.php/99999999` | **HTTP 410**, `<h1>Kinoprogramm</h1>`, "Zu ihrer Anfrage konnten keine Ergebnisse gefunden werden." |
- **No date parameter:** `kinodetail.php/30200?datum=29.11.2026` returned the same rows (the value is only echoed into the Stadtplan link).
- **Headers:** `content-type: text/html; charset=utf-8`, `cache-control: s-maxage=120`. There is **no ETag, Last-Modified or Set-Cookie**, so conditional GET is impossible.
- **Encoding:** non-ASCII is raw UTF-8 (`Königreich`, `Blutgräfin`). Titles also contain `&#039;` and `&amp;`, and template text uses `&uuml;` and `&auml;`, so always HTML-unescape. Line endings are mixed (the first table row uses LF, later rows CRLF), so never parse line by line.
- **Global horizon:** every page (index, cinema, film) embeds the search form, where `select#kino_datum option[value]` holds `dd.MM.yyyy` values. Today: `28.11.2026` ("Heute") through `02.12.2026`. This shows the last date in the database without an extra request.

**Cinema page selectors (jsoup syntax):**
- Cinema name: `#layout-grid__area--maincontent > h1.top`. This is the berlin.de name, e.g. "Babylon" for Babylon Mitte, "Kino in der KulturBrauerei Berlin".
- Address: `div.article-attributes span.street-address` / `span.postal-code` / `span.locality` ("Berlin - Mitte"). Phone: `dd > span.span`.
- Program block: the `div.modul-accordion` whose `h2.title` starts with `Filme im `. Its films are `> ul.js-accordion > li`. Scope selectors to this block, because the transit section (`section.modul-publictransport`) also uses `js-accordion` and panels.
- Film title: `li span.js-accordion__trigger` (text). **It carries the version suffix of the film's first row** (see §5), e.g. `Wie verhext (OmU)`.
- Film ID: `li div.js-accordion__panel a[href*="/kino/_bin/filmdetail.php/"]`, then `filmdetail\.php/(\d+)`. Do **not** take the first `<a>`. On chain cinemas (CineStar, KulturBrauerei, UCI) a `div.inner.ucl > a.trakkking` ticket link comes before the `<p>`.
- Date rows: `li table.table--compact > tbody > tr`. `td:eq(0)` is the date `^(Mo|Di|Mi|Do|Fr|Sa|So), (\d{2})\.(\d{2})\.(\d{2})$`. `td:eq(1)` holds the times: split on `,\s*`, then match each against `^(\d{2}):(\d{2})(?: \(([^)]+)\))?$`. No suffix means the German version.
- Films are sorted alphabetically. **The same date can appear in several rows for one film** (one row per version, in no fixed order), e.g. Panem at Zoo Palast has `Sa, 28.11.26 | 13:00, 20:30, 22:40` and `Sa, 28.11.26 | 11:00 (OV), 16:45 (OV), 22:40 (OV)`.

Trimmed raw excerpt (`kinodetail-30200-fsk.html`; the chain variant is from `kinodetail-32139-cinestar-cubix.html`):
```html
<div class="modul-accordion">
    <h2 class="title">Filme im fsk</h2>
    <ul class="js-accordion" role="presentation" ...>
<!--start: trefferlistekino_erstezeile-->
<li>
<span class="js-accordion__heading" aria-expanded="false" role="button" tabindex="0">
    <span class="js-accordion__trigger">Parallele Leben (OmU)</span>
</span>
<div class="js-accordion__panel" role="region" style="display: none">
    <!-- chain cinemas only: -->
    <!-- <div class="inner ucl" ...><a class="trakkking" href="http://www.cinestar.de/de/kino/...">...Tickets...</a></div> -->
        <p>
        "<a href="/kino/_bin/filmdetail.php/317641/" title="Link auf
        Detailansicht zum Film">Parallele Leben (OmU)</a>" läuft im "fsk" zu
        folgenden Zeiten:
    </p>
    <div class="table-responsive-wrapper">
        <table class="table--compact">
            <thead><tr><th>Tag</th><th>Zeit</th></tr></thead>
            <tbody>
            <tr>
                <td>Sa, 28.11.26</td>
                <td>12:30 (OmU), 20:00 (OmU)</td>
            </tr>
<!--ende: trefferlistekino_erstezeile-->
<tr>
<td>So, 29.11.26</td><td>20:00 (OmU)</td>
</tr>
</tbody></table></div></div></li>
```

## 3. robots.txt and terms
- The relevant `User-agent: *` rules are `Disallow: /*/(S(*))` (ASP.NET session URLs), `Disallow: /kino/_bin/trefferliste.php`, `/land/kalender/print/`, `/land/kalender/qrcode.php`, `/presse/pressemitteilungen/index/search/` and `/stadtplan`.
- **So `/kino/`, `/kino/_bin/kinodetail.php/*`, `/kino/_bin/filmdetail.php/*`, `rss.php` and `*.php` in general are allowed. Only `trefferliste.php` is disallowed.** `Disallow: /kino/` exists only for `AdsBot-Google` and `AdsBot-Google-Mobile`, which does not apply to us.
- Do **not** follow the `http://www.Berlin.de/stadtplan/?...` link on every cinema page (it falls under `/stadtplan`, which is disallowed).
- The comment header of robots.txt is effectively the terms for automated access. A bot must identify itself clearly and uniquely in the User-Agent and must be fully REP-compliant. It may be blocked at any time. Accessing disallowed pages, or not identifying as a bot, counts as unauthorised misuse.
- Impressum (`/wir-ueber-uns/impressum/`): the site is operated by BerlinOnline GmbH, which also edits "Kultur und Ausgehen". Layout, texts and "die Sammlung der Beiträge" are protected by copyright, and the operator writes: "Die Nutzung der Inhalte ist nur im Rahmen der gesetzlichen Bestimmungen zulässig."
- There is no separate Nutzungsbedingungen or AGB page: `/wir-ueber-uns/agb/` returns 301 to the Impressum. The "Benutzungshinweise" page covers only browsers and accessibility.
- **The source of the cinema data is not named** on the kino, film or Impressum pages. Chain cinemas carry ticket links to cinestar.de and uci-kinowelt.de, which suggests chain feeds, but that is not stated.
- Practical reading (not legal advice): low-rate, identified, personal, non-commercial fetching of the allowed pages fits the stated rules. Keep the output private and do not republish the collection.

## 4. Freshness (fetched 2026-11-28 ~22:38; today = Sa 28.11, tomorrow = So 29.11)
| KinoID | h1 name | Dates listed | Today | Tomorrow |
|---|---|---|---|---|
| 30161 | Babylon (Mitte) | Sa 28.11 to Mi 02.12 | yes | yes |
| 30200 / 30241 / 37112 / 38567 | fsk / Zoo Palast / UCI Luxe Mercedes Platz / Arsenal | Sa 28.11 to Mi 02.12 | yes | yes |
| **32139** | CineStar Cubix am Alexanderplatz | Sa 28.11 to Mi 02.12 | yes | yes |
| **30245** | Kino in der KulturBrauerei Berlin | Sa 28.11 to Mi 02.12 | yes | yes |
| 30158, 36448, 38197, 30219, 30226, 30151, 30223, 30246 | Babylon Kreuzberg, Il Kino, Wolf, Lichtblick, Krokodil, Acud, Moviemento, Xenon | Sa 28.11 to Mi 02.12 | yes | yes |
| 30247 | Zeughauskino | Sa to Di (no Mi) | yes | yes |
| 36676 | Sinema Transtopia | Sa, So, Mi | yes | yes |
| 34147 | Zeiss-Großplanetarium | Sa, So, Di, Mi | yes | yes |
| 31574 | Multikulturelles Centrum Templin | So, Mo, Mi | **no** | yes |
- **The known offenders were fresh today.** Cubix was checked offline against the CineStar API sample in `research/samples/cinestar/api_cinema_3_show.json`: the start times for 29.11 to 02.12 match exactly (36/28/27/28 shows, none missing on either side). For 28.11 the CineStar API lists only the 5 remaining evening shows, while berlin.de lists all 45 of the day. **Today's past screenings stay on the page; filter by clock time yourself.**
- The server drops past *days*. No page contained a date before today, although the film week started Thu 26.11 (e.g. Wiener Blues, Filmstart 19.11.26, is shown only from 28.11). The horizon ends at the end of the German film week (Wednesday). **So on Wednesday evening, "tomorrow" (Thursday) is probably absent until the new week is loaded.** This is unverified; re-check on a Wednesday.
- So a "last date in the past" will never be seen, and the pages have no "Stand" or update timestamp in the HTML or headers.
- **How to detect a stale cinema:**
  1. HTTP 410 means the ID is gone or unknown (verified).
  2. Compute `horizon` as the last `#kino_datum` option. A target date beyond `horizon` means "not yet published" globally, not a stale cinema.
  3. Per cinema, with `D` = the set of dates present: **stale-suspect** if no "Filme im" block or zero rows. The exact markup of that empty state was not observed; this is what a feed that missed the new film week should look like.
  4. Also stale-suspect if `D` contains no date ≥ the target date while `horizon` ≥ the target date.
  5. If the target date is absent but `D` has *later* dates, the cinema is **closed that day**, not stale (Templin today, Zeughauskino Wednesday).
  6. For Cubix and KulturBrauerei prefer the chain adapter. Optionally compare the number of shows per day with it and flag large deviations.
- Completeness for arthouse cinemas was not verified. Babylon Mitte (19 rows in 5 days) and Arsenal (8 rows) look sparse; cross-check them against their own sites in Phase 1.

## 5. Fields
- **Exact raw time suffixes seen** (361 occurrences on 19 distinct cinema pages; the same 4 tokens appear on the film pages): `(OV)`, `(OmU)`, `(OmenglU)` and `(DFmEnglU)` (Babylon Kreuzberg; German version with English subtitles). The suffix is written **per time**: `17:30 (OmU), 20:30 (OmU)`.
- **Not seen:** `(OmeU)`, `(engl. OF)`, `(3D)` or combined suffixes. **3D is part of the title and has its own film ID**: "Wie verhext" is 317714, "Wie verhext 3D" is 318215, and "Antarctica 3D" is another example.
- **Title suffix:** it equals the first row's version, so the same film ID shows as `Wild Horse Nine (OmU)` at fsk but `Wild Horse Nine` at Zoo Palast. The casing can differ from the cell: the title has `(DFmenglU)` while the cell has `(DFmEnglU)`. Strip only a trailing *known* version token, case-insensitively. Titles can contain other parentheses: `Goldrausch (1925) (OmU)`, `Raumgeben (7) (OV)`, `Nosferatu - ... (1921) (OmenglU)`.
- **Film page** fields are in `div.article-attributes dl.list--horizontal` as `dt.title` and `dd.text` pairs, with a trailing `&nbsp;` to trim:
  - `Filmstart:` `19.11.26`
  - `Genre:` exactly **one** genre (`Action`, `Tragikomödie`, `Stummfilm`)
  - `Darsteller:` and `Regie:`
  - `Länge:` `158 min`
  - `FSK:` `6` or `k.A.`
  - `Land:` and `Jahr:`
  - The title is in `h1` (it can include a version, e.g. `Goldrausch (1925) (OmU)`). The synopsis is a `<p>` before `.article-attributes`.
- **No original-title field.** Event entries are minimal: 318391 "Around International Film Festival" has only `FSK: k.A.` and no synopsis.
- **The cinema page has no genres, runtime or FSK.** The `kino_genre` select in the search form is a global list, not per film.
- Special events and series appear as normal "films": `Sneak Preview` (10002), `Japan #3`, `San Sebastián@Babylon`, `Peak Performance Film Tour`, `Filmmaker's Choice: …`, `Royal Ballet & Opera …`, `Parkway Drive: Home`.
- One `23:59` was seen (Babylon, Nosferatu), which is probably a midnight show. No `00:xx` to `05:xx` times were seen.
  Times within a cell are always in ascending order (177 multi-time cells checked). So the parser reads a time
  earlier than the one before it (`22:30, 00:15`) as the next calendar day. A row starting with a time before 05:00
  stays on its own day with a warning: whether berlin.de files after-midnight shows under the evening before is
  still unverified.

## 6. Request budget
- **Showtimes: 1 request per cinema, so about 40 per refresh**, and today plus tomorrow cost the same as one day. At 2 s spacing a refresh takes about 80 to 100 s. The CDN caches pages for 120 s, so the data changes slowly; 1 or 2 refreshes a day is enough (e.g. 06:00 plus around 14:00).
- **Genres, runtime and FSK need film pages.** The 18 cinemas sampled have 148 distinct film IDs (248 film-cinema pairs), so expect roughly 200 to 300 IDs for 40 cinemas.
- Film metadata is static per ID, so cache it for weeks (not just a day) and fetch only unseen IDs. Spread the first backfill over several runs, e.g. at most 30 per run. In steady state that is a few dozen new IDs per week (Thursday releases plus one-off events).

## 7. Recommended adapter strategy and pitfalls
- For each configured KinoID: send a sequential `GET kinodetail.php/<id>` with an identifying UA and ≥2 s delay, and never touch `trefferliste.php` or `/stadtplan`.
- Map 410 to "cinema removed". Parse `#kino_datum` for the horizon, then the "Filme im" block, then `li` and rows.
- Explode the comma-separated times into separate showtimes with a version: none means German; otherwise map `OV`, `OmU`, `OmenglU`, `DFmEnglU`, and keep unknown tokens raw and log them.
- Keep only today and tomorrow, and drop times already in the past. Deduplicate (film ID, date, time, version), because rows repeat per version.
- Pitfalls:
  - The year format is 2-digit `yy`: build dates as 20yy, or better, choose the year that is nearest to today. Week windows cross New Year, which matters at the end of December.
  - Weekday labels are German (`Mo`, `Di`, `Mi`, `Do`, `Fr`, `Sa`, `So`). Cross-check the weekday against the parsed date as a sanity test.
  - The film title carries the first row's version, with inconsistent casing, so normalise it, use the film ID as the key and take the version from each time.
  - Chain cinemas have an extra ticket-link `div` (`a.trakkking`) in the panel; select links by `href*=filmdetail.php/`.
  - Encoding: UTF-8 plus HTML entities, and mixed CRLF/LF. Use a real HTML parser (jsoup) on the raw bytes with UTF-8.
  - Day-level server filtering means a missing date is ambiguous (closed versus stale); see the rules in §4. The Wednesday-to-Thursday gap is likely.
  - Events and series appear as films with sparse metadata, and a genre may be missing.
  - A missing `dt` row (e.g. no `Genre:`) is normal; treat every film-page field as optional.
  - There is no conditional GET; caching is up to us.
  - The cinema h1 names differ from common names ("Babylon" is Babylon Mitte), so key cinemas by KinoID.

## 8. Saved samples (`research/samples/berlin-de/`, raw and untrimmed; each has a `.headers.txt`)
| File | Content |
|---|---|
| `robots.txt` | berlin.de robots.txt (2026-08-12 version) |
| `kino-index.html`, `kino-bin-index.html` | `/kino/` landing page; `/kino/_bin/index.php` with the search form, date horizon select and kino ID dropdown (97 cinemas) |
| `kino-rss.xml` | `/kino/_bin/rss.php` Neustarts RSS (no showtimes) |
| `kinodetail-30161-babylon-mitte.html`, `-30200-fsk.html`, `-30241-zoo-palast.html`, `-38567-arsenal.html` | Arthouse and repertory cinema pages: multi-time cells, OmU/OV/OmenglU, Zoo Palast with several rows per date |
| `kinodetail-32139-cinestar-cubix.html`, `-30245-kulturbrauerei.html`, `-37112-uci-luxe.html` | "Known offender" or chain pages with the `a.trakkking` ticket-link variant (fresh today, so not a stale fixture) |
| `kinodetail-30158-babylon-kreuzberg.html` | `(DFmEnglU)` cells and a `(DFmenglU)` title (casing mismatch) |
| `kinodetail-30151-acud`, `-30219-lichtblick`, `-30223-moviemento`, `-30226-krokodil`, `-30246-xenon`, `-36448-il-kino`, `-38197-wolf-kino`, `-36676-sinema-transtopia`, `-30247-zeughauskino`, `-34147-planetarium` `.html` | More arthouse pages (sparse days, Zeughauskino without Wednesday) |
| `kinodetail-31574-mc-templin.html` | Today absent but later days present ("closed today" fixture) |
| `kinodetail-30200-fsk-datum-param.html` | `?datum=29.11.2026`, which is ignored (same rows) |
| `kinodetail-99999999-nonexistent.html` | HTTP 410 page for an unknown ID |
| `filmdetail-317282-tribute-von-panem.html` | Full metadata, tables for 36 cinemas (inverse view) |
| `filmdetail-315936-wiener-blues.html`, `filmdetail-10801-goldrausch-1925.html` | Arthouse film (FSK 6), and a classic whose title has a year plus `(OmU)` |
| `filmdetail-318391-around-intl-film-festival.html` | Event entry with only `FSK: k.A.` |
| `impressum.html`, `nutzungshinweise.html`, `agb.headers.txt` | Terms evidence (`/agb/` returns 301 to the Impressum) |

The stale-cinema fixture is still missing: no stale page was observed today. Capture one on a Thursday or Friday, when a missed week-feed would show. The helper scripts are in the session scratchpad (`berlin-de/parse_kino.py`, `compare_cubix.py`); they are research-only.
