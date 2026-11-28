# Cinema master data – verification against berlin.de (Phase 0)

Status: research draft, fetched **2026-11-28** (Sat). No application code.
Machine-readable version: [`cinemas.draft.yaml`](cinemas.draft.yaml).

## Sources and method

- `https://www.berlin.de/robots.txt` was read first. For `User-agent: *` it only disallows `/kino/_bin/trefferliste.php`, `/stadtplan`, `/*/(S(*))` and a few non-cinema paths. **`azkino.php` and `kinodetail.php` are allowed.** The robots.txt header also requires a clearly identifying User-Agent and full REP compliance.
- **A–Z index** (`azkino.php?firstchar=X`): pager letters are A B C D E F H I K L M N O P R S T U W X Y Z. There are no digit, umlaut, G, J, Q or V pages. Index pages list only name + link, **no addresses**. Every berlin.de kino page also has the search form's `<select name="kino">` with the **complete list of 97 cinemas (ID → name)**. I used that list as the master index and spot-checked it against index pages A, B and Y: identical entries and IDs. So I did not fetch the other 19 letter pages.
- **Detail pages** (`kinodetail.php/<ID>`) for all 41 needed cinemas + 27 extras. Each gives the exact name (`<h1>`), street, PLZ, a berlin.de locality label (old pre-2001 district names, e.g. "Berlin - Prenzlauer Berg"), phone and the current program (window shown: 28.11.–02.12.2026).
- **Ring check:** I took the Ringbahn geometry from OpenStreetMap (route relation S41, 179 ways, closed polygon, via Overpass API) and geocoded each Berlin address with Nominatim (OSM). Then I ran a point-in-polygon test and measured the distance to the ring line. Bezirk/Ortsteil come from PLZ + OSM address hierarchy (official 12 Bezirke / 96 Ortsteile).
- Requests: 72 to berlin.de (robots + 3 index + 68 detail), sequential, ≥2.5 s apart; 1 Overpass; 55 Nominatim (2 s apart). Raw files: `research/samples/berlin-de-masterdata/` (OSM/Nominatim responses in `osm/`).
- "verified" = ID resolves (HTTP 200, no redirect), `<h1>` equals the index name, an address is present, and at least one showtime is listed.

## Master data table

| key (kebab-case) | berlin.de name | berlin.de ID | verified? | address | Bezirk / Ortsteil | insideRing (owner) | doubt? | chain source |
|---|---|---|---|---|---|---|---|---|
| `babylon-mitte` | Babylon | 30161 | yes (14 titles / 35 showtimes) | Rosa-Luxemburg-Str. 30, 10178 Berlin | Mitte / Mitte | true | no (inside, 2.3 km from ring line) | berlin.de only |
| `central` | Central | 30170 | yes (8 titles / 27 showtimes) | Rosenthaler Str. 39, 10178 Berlin | Mitte / Mitte | true | no (inside, 2.8 km from ring line) | berlin.de only |
| `hackesche-hoefe` | Hackesche Höfe Kino | 30203 | yes (25 titles / 112 showtimes) | Rosenthaler Str. 40-41, 10178 Berlin | Mitte / Mitte | true | no (inside, 2.7 km from ring line) | berlin.de only |
| `international` | International | 30206 | yes (2 titles / 15 showtimes) | Karl-Marx-Allee 33, 10178 Berlin | Mitte / Mitte | true | no (inside, 2.3 km from ring line) | yorck.de |
| `cinestar-cubix` | CineStar Cubix am Alexanderplatz | 32139 | yes (27 titles / 164 showtimes) | Rathausstr. 1, 10178 Berlin | Mitte / Mitte | true | no (inside, 2.8 km from ring line) | cinestar.de |
| `acud` | Acud Kino | 30151 | yes (15 titles / 29 showtimes) | Veteranenstr. 21, 10119 Berlin | Mitte / Mitte | true | no (inside, 1.7 km from ring line) | berlin.de only |
| `kulturbrauerei` | Kino in der KulturBrauerei Berlin | 30245 | yes (24 titles / 133 showtimes) | Schönhauser Allee 36, 10435 Berlin | Pankow / Prenzlauer Berg | true | no (inside, 1.0 km from ring line) | cinestar.de |
| `filmtheater-am-friedrichshain` | Filmtheater am Friedrichshain | 30195 | yes (11 titles / 79 showtimes) | Bötzowstr. 1-5, 10407 Berlin | Pankow / Prenzlauer Berg | true | no (inside, 1.3 km from ring line) | yorck.de |
| `lichtblick` | Lichtblick | 30219 | yes (10 titles / 20 showtimes) | Kastanienallee 77, 10435 Berlin | Pankow / Prenzlauer Berg | true | no (inside, 1.5 km from ring line) | berlin.de only |
| `kino-intimes` | Kino Intimes | 30207 | yes (13 titles / 49 showtimes) | Boxhagener Str. 107, 10245 Berlin | Friedrichshain-Kreuzberg / Friedrichshain | true | no (inside, 1.1 km from ring line) | berlin.de only |
| `uci-luxe-mercedes-platz` | UCI Luxe Mercedes Platz | 37112 | yes (47 titles / 249 showtimes) | Mildred-Harnack-Str. 13, 10243 Berlin | Friedrichshain-Kreuzberg / Friedrichshain | true | no (inside, 1.8 km from ring line) | uci-kinowelt.de |
| `tilsiter-lichtspiele` | Tilsiter-Lichtspiele | 30235 | yes (9 titles / 38 showtimes) | Richard-Sorge-Str. 25 a, 10249 Berlin | Friedrichshain-Kreuzberg / Friedrichshain | true | no (inside, 0.9 km from ring line) | berlin.de only |
| `b-ware-ladenkino` | B-ware! Ladenkino | 35211 | yes (49 titles / 106 showtimes) | Gärtnerstr. 19, 10245 Berlin | Friedrichshain-Kreuzberg / Friedrichshain | true | no (inside, 0.9 km from ring line) | berlin.de only |
| `yorck` | Yorck/New Yorck | 30202 | yes (9 titles / 37 showtimes) | Yorckstr. 86, 10965 Berlin | Friedrichshain-Kreuzberg / Kreuzberg | true | no (inside, 2.2 km from ring line) | yorck.de |
| `fsk` | fsk | 30200 | yes (8 titles / 25 showtimes) | Segitzdamm 2, 10969 Berlin | Friedrichshain-Kreuzberg / Kreuzberg | true | no (inside, 3.3 km from ring line) | berlin.de only |
| `moviemento` | Moviemento | 30223 | yes (17 titles / 52 showtimes) | Kottbusser Damm 22, 10967 Berlin | Friedrichshain-Kreuzberg / Kreuzberg | true | no (inside, 2.4 km from ring line) | berlin.de only |
| `sputnik-suedstern` | Sputnik Südstern | 31975 | yes (21 titles / 51 showtimes) | Hasenheide 54, 10967 Berlin | Friedrichshain-Kreuzberg / Kreuzberg | true | no (inside, 2.6 km from ring line) | berlin.de only |
| `neues-off` | Neues Off | 30224 | yes (4 titles / 12 showtimes) | Hermannstr. 20, 12049 Berlin | Neukölln / Neukölln | true | no (inside, 1.8 km from ring line) | yorck.de |
| `passage` | Passage | 30228 | yes (10 titles / 52 showtimes) | Karl-Marx-Str. 131-133, 12043 Berlin | Neukölln / Neukölln | true | no (inside, 0.9 km from ring line) | yorck.de |
| `rollberg` | Rollberg Kinos | 30231 | yes (8 titles / 66 showtimes) | Rollbergstr. 70, 12049 Berlin | Neukölln / Neukölln | true | no (inside, 1.2 km from ring line) | yorck.de |
| `wolf` | Wolf Kino | 38197 | yes (13 titles / 40 showtimes) | Weserstr. 59, 12045 Berlin | Neukölln / Neukölln | true | no (inside, 1.1 km from ring line) | berlin.de only |
| `odeon` | Odeon | 30227 | yes (2 titles / 12 showtimes) | Hauptstr. 116, 10827 Berlin | Tempelhof-Schöneberg / Schöneberg | true | borderline but consistent: inside, only 323 m from ring line | yorck.de |
| `xenon` | Xenon | 30246 | yes (4 titles / 9 showtimes) | Kolonnenstr. 5-6, 10827 Berlin | Tempelhof-Schöneberg / Schöneberg | true | no (inside, 0.7 km from ring line) | berlin.de only |
| `eva-lichtspiele` | Eva-Lichtspiele | 30189 | yes (7 titles / 18 showtimes) | Blissestr. 18, 10713 Berlin | Charlottenburg-Wilmersdorf / Wilmersdorf | true | no (inside, 0.8 km from ring line) | berlin.de only |
| `bundesplatz-kino` | Bundesplatz-Kino | 30166 | yes (10 titles / 21 showtimes) | Bundesplatz 14, 10715 Berlin | Charlottenburg-Wilmersdorf / Wilmersdorf | true | borderline but consistent: inside, only 141 m from ring line | berlin.de only |
| `zoo-palast` | Zoo Palast | 30241 | yes (15 titles / 101 showtimes) | Hardenbergstr. 29a, 10623 Berlin | Charlottenburg-Wilmersdorf / Charlottenburg | true | no (inside, 3.0 km from ring line) | berlin.de only |
| `delphi-filmpalast` | Delphi Filmpalast | 30184 | yes (4 titles / 16 showtimes) | Kantstr. 12 a, 10623 Berlin | Charlottenburg-Wilmersdorf / Charlottenburg | true | no (inside, 2.7 km from ring line) | yorck.de |
| `delphi-lux` | Delphi LUX | 36969 | yes (24 titles / 115 showtimes) | Kantstr. 10, 10623 Berlin | Charlottenburg-Wilmersdorf / Charlottenburg | true | no (inside, 2.8 km from ring line) | yorck.de |
| `kant-kino` | Kant Kino | 30208 | yes (17 titles / 76 showtimes) | Kantstr. 54, 10627 Berlin | Charlottenburg-Wilmersdorf / Charlottenburg | true | no (inside, 1.6 km from ring line) | yorck.de |
| `filmkunst-66` | Filmkunst 66 | 30191 | yes (1 titles / 1 showtimes) | Bleibtreustr. 12, 10623 Berlin | Charlottenburg-Wilmersdorf / Charlottenburg | true | no (inside, 2.1 km from ring line) | berlin.de only |
| `cinema-paris` | Cinema Paris | 30173 | yes (2 titles / 14 showtimes) | Kurfürstendamm 211, 10719 Berlin | Charlottenburg-Wilmersdorf / Charlottenburg | true | no (inside, 2.2 km from ring line) | yorck.de |
| `klick` | KLICK Kino | 37946 | yes (4 titles / 5 showtimes) | Windscheidstr. 17, 10627 Berlin | Charlottenburg-Wilmersdorf / Charlottenburg | true | no (inside, 1.0 km from ring line) | berlin.de only |
| `cinemaxx-potsdamer-platz` | CinemaxX Berlin | 30176 | yes (44 titles / 368 showtimes) | Potsdamer Str. 5, 10785 Berlin | Mitte / Tiergarten | true | no (inside, 3.4 km from ring line) | cinemaxx.de |
| `babylon-kreuzberg` | Babylon Kreuzberg | 30158 | yes (6 titles / 28 showtimes) | Dresdener Str. 126, 10999 Berlin | Friedrichshain-Kreuzberg / Kreuzberg | true | no (inside, 3.1 km from ring line) | yorck.de |
| `cineplex-neukoelln-arcaden` ✚ | Cineplex Neukölln Arcaden | 30209 | yes (30 titles / 149 showtimes) | Karl-Marx-Str. 66, 12043 Berlin | Neukölln / Neukölln | true (added) | no (inside, 1.5 km from ring line) | berlin.de only (Cineplex chain, no adapter) |
| `zeughauskino` ✚ | Zeughauskino | 30247 | yes (8 titles / 8 showtimes) | Unter den Linden 2, 10117 Berlin | Mitte / Mitte | true (added) | no (inside, 3.4 km from ring line) | berlin.de only |
| `il-kino` ✚ | Il Kino | 36448 | yes (9 titles / 23 showtimes) | Nansenstr. 22, 12047 Berlin | Neukölln / Neukölln | true (added) | no (inside, 1.8 km from ring line) | berlin.de only |
| `filmrauschpalast` ✚ | Filmrauschpalast | 30193 | yes (6 titles / 12 showtimes) | Lehrter Str. 35, 10557 Berlin | Mitte / Moabit | true (added) | no (inside, 0.5 km from ring line) | berlin.de only |
| `zeiss-grossplanetarium` ✚ | Zeiss-Großplanetarium | 34147 | yes (14 titles / 18 showtimes) | Prenzlauer Allee 80, 10405 Berlin | Pankow / Prenzlauer Berg | true (added) | borderline: inside, only 86 m from ring line; planetarium shows, not regular films | berlin.de only |
| `kino-in-der-koenigstadt` ✚ | Kino & Bar in der Königstadt | 37981 | yes (2 titles / 2 showtimes) | Straßburger Str. 55, 10405 Berlin | Pankow / Prenzlauer Berg | true (added) | no (inside, 1.9 km from ring line) | berlin.de only |
| `z-inema` ✚ | Z-inema | 32149 | yes (1 title / 1 showtime) | Bergstr. 2, 10115 Berlin | Mitte / Mitte | true (added) | no (inside, 2.2 km from ring line) | berlin.de only |
| `cosima` | Cosima-Filmtheater | 30183 | yes (9 titles / 19 showtimes) | Sieglindestr. 10, 12159 Berlin | Tempelhof-Schöneberg / Friedenau | false | borderline but consistent: outside, only 89 m from ring line | berlin.de only |
| `adria` | Adria Filmtheater | 30152 | yes (1 titles / 16 showtimes) | Schloßstr. 48, 12165 Berlin | Steglitz-Zehlendorf / Steglitz | false | no (outside, 2.5 km from ring line) | berlin.de only |
| `blauer-stern` | Blauer Stern | 30162 | yes (4 titles / 34 showtimes) | Hermann-Hesse-Str. 11, 13156 Berlin | Pankow / Niederschönhausen | false | no (outside, 3.4 km from ring line) | yorck.de |
| `toni-und-tonino` | Toni & Tonino | 30201 | yes (9 titles / 42 showtimes) | Max-Steinke Str. 43, 13086 Berlin | Pankow / Weißensee | false | no (outside, 1.5 km from ring line) | berlin.de only |
| `union-friedrichshagen` | Union Friedrichshagen | 34524 | yes (20 titles / 67 showtimes) | Bölschestr. 69, 12587 Berlin | Treptow-Köpenick / Friedrichshagen | false | no (outside, 11.6 km from ring line) | berlin.de only |
| `arsenal` | Arsenal | 38567 | yes (7 titles / 8 showtimes) | Gerichtstr. 53, 13347 Berlin | Mitte / Wedding | false | borderline but consistent: outside, only 146 m from ring line | berlin.de only |
| `capitol-dahlem` | Capitol Dahlem | 30168 | yes (3 titles / 16 showtimes) | Thielallee 36, 14195 Berlin | Steglitz-Zehlendorf / Dahlem | — (not classified) | owner n/a; geometry: outside, 3.4 km from ring line | yorck.de |

✚ = added on 2026-11-28 at the owner's request (the seven extra inside-ring cinemas from section 4). The list now has **48 cinemas**: 41 inside the ring, 7 outside. Not added: Kino Zukunft (on the ring line, side undecidable) and Colosseum (no program).

Chain assignment follows the owner's chain list, unchanged. For CineStar, both houses carry the CineStar brand. berlin.de calls the KulturBrauerei house "Kino in der KulturBrauerei Berlin", without the brand.

## Notes

### 1. ID / name verification

- **All 41 IDs exist and are current**: HTTP 200, no redirects, no "no program" pages. Every one lists showtimes for 28.11.–02.12.2026.
- **Owner-unverified IDs confirmed:** Acud 30151 = "Acud Kino"; B-ware! 35211 = "B-ware! Ladenkino".
- **Missing IDs found:** **Babylon Kreuzberg = 30158** (under B, not Y). **Capitol Dahlem = 30168**. Don't confuse it with ID **1011 "Capitol"**, which is in Königs Wusterhausen (Umland).
- **berlin.de names that differ from the owner's names** (use these when matching):
  "Babylon" (no "Mitte"), "Kino in der KulturBrauerei Berlin", "CineStar Cubix am Alexanderplatz", "CinemaxX Berlin" (= Potsdamer Platz), "Delphi LUX" (capital D), "Yorck/New Yorck", "Rollberg Kinos", "Wolf Kino", "KLICK Kino", "Cosima-Filmtheater", "Adria Filmtheater", "Hackesche Höfe Kino".
- **Thin programs on berlin.de** (could be complete, or a coverage gap; check against the cinema's own site before relying on berlin.de alone): Filmkunst 66 (1 title / 1 showtime in the window), KLICK Kino (4 / 5, nothing after 30.11.).

### 2. Address / district discrepancies on berlin.de

- **Lichtblick (30219):** berlin.de label says "Berlin - Mitte", but Kastanienallee 77, 10435 is **Prenzlauer Berg** (Bezirk Pankow). Don't take district from berlin.de's locality label.
- **Arsenal (38567):** berlin.de gives Gerichtstr. 53, 13347. The silent green Kulturquartier is usually given as Gerichtstraße 35. Confirm on the Arsenal site.
- **Rollberg (30231):** berlin.de PLZ 12049; the OSM address point has 12053. Minor; kept 12049.
- **Toni & Tonino (30201):** berlin.de writes "Max-Steinke Str." (missing hyphen).
- **berlin.de geo-coordinates are unreliable.** The "Verkehrsanbindungen" block is computed from them, and it lists stops in Schöneiche for Babylon Mitte, "S Zehlendorf" for CinemaxX Potsdamer Platz and Prenzlau for Cinestar Frankfurt (Oder). **Don't use berlin.de coordinates or transit data**; geocode the address instead.
- berlin.de's locality labels use **old district names** (Prenzlauer Berg, Tiergarten, Wedding, Treptow, Köpenick, Weißensee, Zehlendorf…). The table uses the official Bezirk + Ortsteil.

### 3. Inside/outside-ring sanity check (owner classification NOT changed)

- **No conflicts.** All 34 "inside" cinemas fall inside the OSM Ringbahn polygon. All 6 "outside" cinemas fall outside.
- **Borderline but consistent** (< 400 m from the ring line; geocoding error is ~10–50 m, so the side is reliable but the "spirit" of the boundary may matter):
  - `cosima`: outside, **89 m** (Friedenau, just south of the ring at Bundesplatz)
  - `bundesplatz-kino`: inside, **141 m** (PLZ 10715 Wilmersdorf side of the tracks)
  - `arsenal`: outside, **146 m** (just north of S Wedding; re-check if the house number is corrected)
  - `odeon`: inside, **323 m**
- **Eva-Lichtspiele: no doubt.** It is 750 m inside the ring (Blissestraße, north of Heidelberger Platz).
- **Capitol Dahlem:** the owner gave no ring classification. Geometry says outside (3.4 km). The YAML proposes `insideRing: false`, marked as proposed.

### 4. Other cinemas in the berlin.de directory not on the owner's list

The directory lists 97 cinemas: 41 above + 56 others. The "Freiluftkinos" option currently lists no open-air cinemas (off-season). Expect extra open-air IDs in summer.

**Berlin, inside the ring (fetched + geometry-checked) – candidates to add:**

| berlin.de name | ID | address | Bezirk / Ortsteil | ring (OSM) | program 28.11.–02.12. | remark |
|---|---|---|---|---|---|---|
| Cineplex Neukölln Arcaden | 30209 | Karl-Marx-Str. 66, 12043 | Neukölln / Neukölln | inside, 1.5 km | 30 titles / 149 shows | multiplex (Cineplex chain, not in owner's chain list) |
| Zeughauskino | 30247 | Unter den Linden 2, 10117 | Mitte / Mitte | inside, 3.4 km | 8 / 8 | DHM repertory cinema |
| Il Kino | 36448 | Nansenstr. 22, 12047 | Neukölln / Neukölln | inside, 1.8 km | 9 / 23 | independent arthouse |
| Filmrauschpalast | 30193 | Lehrter Str. 35, 10557 | Mitte / Moabit | inside, 0.5 km | 6 / 12 | independent |
| Zeiss-Großplanetarium | 34147 | Prenzlauer Allee 80, 10405 | Pankow / Prenzlauer Berg | inside, **86 m** | 14 / 18 | planetarium shows, not regular cinema |
| Kino & Bar in der Königstadt | 37981 | Straßburger Str. 55, 10405 | Pankow / Prenzlauer Berg | inside, 1.9 km | 2 / 2 | small |
| Z-inema | 32149 | Bergstr. 2, 10115 | Mitte / Mitte | inside, 2.2 km | 1 / 1 | very small |
| Kino Zukunft | 35972 | Alt-Stralau 68, 10245 | Friedrichshain-Kreuzberg / Friedrichshain (Stralau) | **on the line (29 m inside)** | 5 / 17 | new address on Stralau. Side is undecidable from geocoding; owner decides |
| Colosseum Filmtheater | 30175 | Schönhauser Allee 123, 10437 | Pankow / Prenzlauer Berg | inside, 177 m | **0 / 0 – no program** | entry exists but shows nothing (closed) |

**Berlin, outside the ring (fetched + geometry-checked):**

| berlin.de name | ID | address | Bezirk / Ortsteil | ring (OSM) | remark |
|---|---|---|---|---|---|
| Krokodil | 30226 | Greifenhagener Str. 32, 10437 | Pankow / Prenzlauer Berg | outside, 441 m (Humann-Kiez, north of tracks) | independent; easy to mistake for "inside" |
| Sinema Transtopia | 36676 | Lindower Str. 20/22, 13347 | Mitte / Wedding | outside, 86 m | independent, 4 shows |
| City Kino Wedding | 30182 | Müllerstr. 74, 13349 | Mitte / Wedding | outside, 2.5 km | independent |
| Cineplex Alhambra | 34187 | Seestr. 94, 13353 | Mitte / Wedding | outside, 1.3 km | multiplex |
| Astra-Filmpalast | 30157 | Sterndamm 69, 12487 | Treptow-Köpenick / Johannisthal | outside, 4.6 km | multiplex-ish, 106 shows |

**Berlin, outside the ring – not fetched (district from name / general knowledge, unverified; all clearly far outside):**
Bali-Kino 30160 (Zehlendorf), BrotfabrikKINO 30211 (Weißensee), Casablanca 30169 (Adlershof), CineMotion Berlin Hohenschönhausen 30174, Cineplex Spandau 30215, Cineplex Titania 30236 (Steglitz/Friedenau area), CineStar Hellersdorf 30177, CineStar Tegel 30181, Kino im Kulturhaus Spandau 30154, Kino Spreehöfe 34313 (Oberschöneweide), Thalia – Movie Magic 30222 (Lankwitz), UCI Kinowelt am Eastgate 30239 (Marzahn), UCI Kinowelt Gropius Passagen 30238 (Neukölln-Gropiusstadt).

**Umland (Brandenburg/Saxony), not relevant for a Berlin service:**
fetched: Capitol 1011 (Königs Wusterhausen), Cinestar 30560 (Frankfurt (Oder)), Concerthaus-Kinos 30304 (Brandenburg a. d. H.), FilmforUM 31487 (Schwedt), Filmgalerie 30666 (Großenhain), Filmpalast 31295 (Oranienburg), Fontane Klub 34177 (Brandenburg a. d. H.), Kino im Hof 31986 (Schwarzheide), Kino-Café 30382 (Dahme), Li-Li Kino 38321 (Lübben), Movie Magic 30466 (Eberswalde), Movieland 30504 (Erkner), Union Filmtheater 31770 (Luckenwalde).
not fetched (by name): CineStar Wildau 30178, Filmmuseum Potsdam 31345, Filmpalast Bernau 30248, Haveltorkino 31364, Movietown Wust 31730, Multikulturelles Centrum Templin 31574, Neue Kammerspiele 30902, OBENKINO im Glad-House 30371, Scala Kulturpalast 34474, Spreewald-Lichtspiele 31035, Thalia 31347, UCI Kinowelt Am Lausitzpark 30663, UCI Kinowelt Potsdam 31348, Union Filmtheater Neuruppin 31216, Weltspiegel 34150, Weltspiegel Kino Finsterwalde 30534.

### 5. Implications for the service (for later phases)

- Store berlin.de ID + exact berlin.de name; match on ID, not name. Names like "Babylon" vs "Babylon Kreuzberg" and "Capitol" vs "Capitol Dahlem" are ambiguous.
- Derive Bezirk/Ortsteil/coordinates yourself. berlin.de's locality label and coordinates have errors (Lichtblick district, transit stops).
- `trefferliste.php` (berlin.de search results, incl. district filter) is **disallowed** by robots.txt. Only `kinodetail.php/<ID>` (per cinema) and `azkino.php` are usable.
