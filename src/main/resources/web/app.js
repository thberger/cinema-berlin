// Kino Berlin web UI. Plain JavaScript, no build step, no framework.
//
// The filter state lives in the page's URL, and the page sends exactly those parameters to
// GET /api/showtimes. So a bookmark is a saved search, and the API is the only data source.
// Everything from the API reaches the page through textContent, never innerHTML: film titles
// come from other sites and must not be able to inject markup.

/** The query parameters the page understands. They are the API's own (a test checks that). */
const PARAMS = ["date", "from", "until", "lead", "area", "film", "versions", "excludeGenres"];

const DEFAULT_LEAD = "15";
const RELOAD_EVERY_MS = 2 * 60 * 1000;
const SEARCH_DELAY_MS = 350;
const BERLIN = "Europe/Berlin";

const SOURCE_STATE = { partial: "nicht für alle Kinos Daten", stale: "keine Daten für diese Tage", unreachable: "nicht erreichbar" };

/** Why a source has nothing for a cinema and day: by its cause if the API knows one, otherwise by its kind. */
const CAUSE = {
  day_dropped: (source) => `${source} zeigt diesen Tag nicht mehr an`,
  ends_earlier: (source) => `das Programm bei ${source} endet vor diesem Tag`,
  no_program: (source) => `kein Programm bei ${source}`,
  page_removed: (source) => `nicht mehr bei ${source} gelistet`,
  bot_check: (source) => `${source} blockiert unsere Abfrage`,
};
const KIND = {
  not_yet_published: (source) => `${source} hat diesen Tag noch nicht veröffentlicht`,
  stale: (source) => `${source} hat keine sicheren Angaben für diesen Tag`,
  unreachable: (source) => `${source} war nicht erreichbar`,
  not_fetched: (source) => `keine Antwort von ${source}`,
};
/** While the service loads new data, look again soon instead of in two minutes. */
const RELOAD_WHILE_LOADING_MS = 20 * 1000;

const form = document.getElementById("filters");
const statusLine = document.getElementById("status");
const results = document.getElementById("results");
const notes = document.getElementById("notes");
const windowLine = document.getElementById("window");
const asOfLine = document.getElementById("asof");
const refreshButton = document.getElementById("refresh");
const filterToggle = document.getElementById("filter-toggle");
const filterSummary = document.getElementById("filter-summary");

/** Kept from the URL although the form has no control for them, so a bookmark keeps them. */
const kept = { from: "", excludeGenres: "" };

// ---------------------------------------------------------------- small helpers

/** Builds an element. Strings become text nodes, so nothing is ever parsed as HTML. */
function el(tag, props = {}, ...children) {
  const node = document.createElement(tag);
  for (const [key, value] of Object.entries(props)) {
    if (value == null || value === false) continue;
    if (key === "class") node.className = value;
    else if (key in node && typeof value !== "string") node[key] = value;
    else node.setAttribute(key, value);
  }
  for (const child of children.flat()) {
    if (child != null && child !== false) node.append(child instanceof Node ? child : String(child));
  }
  return node;
}

const timeOf = (localDateTime) => localDateTime.slice(11, 16);
const dateOf = (localDateTime) => localDateTime.slice(0, 10);

/** "2026-11-29" in Berlin, whatever time zone the phone is set to. */
function berlinToday() {
  // en-CA formats dates as YYYY-MM-DD.
  return new Intl.DateTimeFormat("en-CA", { timeZone: BERLIN }).format(new Date());
}

const isIsoDate = (value) => /^\d{4}-\d{2}-\d{2}$/.test(value) && !Number.isNaN(Date.parse(`${value}T12:00:00Z`));

/** The ISO date [days] after [isoDate]. Noon UTC, so no time zone can move it to another day. */
function addDays(isoDate, days) {
  const date = new Date(`${isoDate}T12:00:00Z`);
  date.setUTCDate(date.getUTCDate() + days);
  return date.toISOString().slice(0, 10);
}

/** "So 29.11." for "2026-11-29"; anything that isn't a date comes back unchanged. */
function dayLabel(isoDate) {
  if (!isIsoDate(isoDate)) return isoDate;
  const date = new Date(`${isoDate}T12:00:00Z`);
  const weekday = new Intl.DateTimeFormat("de-DE", { weekday: "short", timeZone: "UTC" }).format(date).replace(".", "");
  return `${weekday} ${isoDate.slice(8, 10)}.${isoDate.slice(5, 7)}.`;
}

function relativeDayLabel(isoDate) {
  const today = berlinToday();
  if (isoDate === today) return `Heute, ${dayLabel(isoDate)}`;
  if (isoDate === addDays(today, 1)) return `Morgen, ${dayLabel(isoDate)}`;
  return dayLabel(isoDate);
}

/** A UTC instant from the API as Berlin wall-clock time, "14:03". */
function berlinTime(instant) {
  return new Intl.DateTimeFormat("de-DE", { hour: "2-digit", minute: "2-digit", timeZone: BERLIN }).format(new Date(instant));
}

/** "OV,omu" and "OmU,OV" are the same list. */
const canonicalList = (value) => value.split(",").map((s) => s.trim().toLowerCase()).filter(Boolean).sort().join(",");

/**
 * Selects [value] in [select]. If the list has no such option (a value from a bookmark), it adds one,
 * labelled by calling [label]: a function, so the label is only worked out when it is needed.
 */
function choose(select, value, label = () => value, sameAs = (a, b) => a === b) {
  const match = [...select.options].find((option) => sameAs(option.value, value));
  if (match) {
    select.value = match.value;
    return;
  }
  select.append(el("option", { value }, label()));
  select.value = value;
}

// ---------------------------------------------------------------- URL <-> form

/** Only the known parameters, so a link with e.g. tracking parameters still works. */
function paramsFromUrl() {
  const url = new URLSearchParams(location.search);
  const params = new URLSearchParams();
  for (const name of PARAMS) for (const value of url.getAll(name)) params.append(name, value);
  return params;
}

function fillForm(params) {
  const today = berlinToday();
  const rawDate = (params.get("date") ?? "").toLowerCase();
  const date = rawDate === "today" || rawDate === today ? "" : rawDate === addDays(today, 1) ? "tomorrow" : rawDate;
  choose(form.date, date, () => dayLabel(date));
  const lead = params.get("lead") ?? DEFAULT_LEAD;
  choose(form.lead, lead, () => `${lead} Min.`);
  const until = params.get("until") ?? "";
  choose(form.until, until, () => `${until} Uhr`);
  const area = params.get("area") ?? "";
  const sameList = (a, b) => canonicalList(a) === canonicalList(b);
  choose(form.area, area.toLowerCase() === "all" ? "" : area, () => area, sameList);
  const versions = params.get("versions") ?? "";
  choose(form.versions, versions, () => `Eigene: ${versions}`, sameList);
  form.film.value = params.get("film") ?? "";

  const genres = params.get("excludeGenres");
  form.noHorror.checked = genres == null || (genres !== "" && genres.toLowerCase() !== "none");
  kept.excludeGenres = genres != null && form.noHorror.checked && canonicalList(genres) !== "horror" ? genres : "";
  kept.from = params.get("from") ?? "";
  updateUntilLabel();
}

/** The form as query parameters, leaving out what equals the API's default, so URLs stay short. */
function paramsFromForm() {
  const params = new URLSearchParams();
  const put = (name, value) => value && params.set(name, value);
  put("date", form.date.value);
  put("from", kept.from);
  if (form.lead.value !== DEFAULT_LEAD) put("lead", form.lead.value);
  put("until", form.until.value);
  put("area", form.area.value);
  put("film", form.film.value.trim());
  put("versions", form.versions.value);
  if (!form.noHorror.checked) params.set("excludeGenres", "none");
  else put("excludeGenres", kept.excludeGenres);
  return params;
}

/** Without "until", today shows two hours, another day the whole day. */
function updateUntilLabel() {
  const wholeDay = form.date.value !== "" && !kept.from;
  form.until.options[0].textContent = wholeDay ? "ganzer Tag" : "2 Std.";
}

/** What the folded filters say on a phone. Day and times are left out: the line above names them. */
function updateFilterSummary() {
  const label = (select) => select.selectedOptions[0]?.textContent ?? "";
  filterSummary.textContent = [
    label(form.area),
    form.versions.value && label(form.versions),
    form.noHorror.checked ? "ohne Horror" : "mit Horror",
    form.film.value.trim() && `„${form.film.value.trim()}“`,
  ].filter(Boolean).join(" · ");
}

// ---------------------------------------------------------------- loading

let inFlight = null;
let retryTimer = null;
let lastLoaded = 0;

async function load() {
  inFlight?.abort();
  const controller = new AbortController();
  inFlight = controller;
  clearTimeout(retryTimer);
  updateFilterSummary();
  results.setAttribute("aria-busy", "true");

  // URLSearchParams escapes ":" and ","; both are fine in a query string and read better in a bookmark.
  const query = paramsFromForm().toString().replaceAll("%3A", ":").replaceAll("%2C", ",");
  history.replaceState(null, "", query ? `?${query}` : location.pathname);

  let response;
  let body = null;
  try {
    response = await fetch(`/api/showtimes${query ? `?${query}` : ""}`, { signal: controller.signal, headers: { Accept: "application/json" } });
    body = await response.json().catch(() => null);
  } catch (error) {
    if (error.name === "AbortError") return;
    showProblem("Die API ist nicht erreichbar.", 30);
    return;
  } finally {
    if (inFlight === controller) results.setAttribute("aria-busy", "false");
  }

  if (response.status === 401) {
    // The service has a password (WEB_PASSWORD) and the login has expired: log in again, then come back here.
    location.href = `/login?next=${encodeURIComponent(location.pathname + location.search)}`;
  } else if (response.status === 503) {
    // No data yet: the first refresh after a start is still running.
    showProblem("Noch keine Daten: Der erste Abruf nach dem Start läuft noch, das dauert ein paar Minuten.",
      Number(response.headers.get("Retry-After")) || 30);
  } else if (response.status === 400) {
    // The API's message names the parameter and what would have worked (in English).
    showProblem(`Ein Filter passt nicht (${body?.parameter ?? "?"}): ${body?.error ?? ""}`, null, true);
  } else if (!response.ok) {
    showProblem(`Die API antwortet mit Fehler ${response.status}.`, 30);
  } else {
    lastLoaded = Date.now();
    render(body);
  }
}

/** A problem instead of results; [retryInSeconds] tries again on its own. */
function showProblem(message, retryInSeconds, offerReset = false) {
  results.replaceChildren();
  notes.replaceChildren();
  asOfLine.textContent = "";
  const parts = [message];
  if (retryInSeconds) {
    parts.push(` Neuer Versuch in ${retryInSeconds} s.`);
    retryTimer = setTimeout(load, retryInSeconds * 1000);
  }
  statusLine.className = "status problem";
  statusLine.replaceChildren(
    ...parts,
    offerReset ? el("button", { type: "button", onclick: () => { location.href = location.pathname; } }, "Filter zurücksetzen")
      : el("button", { type: "button", onclick: load }, "Neu laden"),
  );
}

/** Asks the service to load everything from the cinema sites now. Only shown to people who may. */
async function startRefresh() {
  refreshButton.disabled = true;
  let message = "";
  try {
    const response = await fetch("/api/refresh", { method: "POST", headers: { Accept: "application/json" } });
    const body = await response.json().catch(() => null);
    if (response.status === 429 && body?.allowedAt) message = `Gerade erst geladen. Wieder möglich ab ${berlinTime(body.allowedAt)} Uhr.`;
    else if (response.status === 401) message = "Bitte melde dich neu an.";
    else if (response.status === 403) message = "Dein Konto darf das nicht.";
    else if (!response.ok) message = `Das hat nicht geklappt (Fehler ${response.status}).`;
  } catch {
    message = "Die API ist nicht erreichbar.";
  }
  if (!message) return load();
  refreshButton.disabled = false;
  asOfLine.className = "asof loading";
  asOfLine.textContent = message;
}

// ---------------------------------------------------------------- rendering

function render(data) {
  const { query, showtimes } = data;
  const sourceNames = Object.fromEntries(data.sources.map((source) => [source.id, source.name]));

  const untilDay = dateOf(query.until) === query.date ? "" : `${dayLabel(dateOf(query.until))} `;
  windowLine.textContent = `${relativeDayLabel(query.date)} · ${timeOf(query.from)}–${untilDay}${timeOf(query.until)} Uhr`;

  statusLine.className = "status";
  const nothing = query.film
    ? `Keine Vorstellung von „${query.film}“ in diesem Zeitfenster. Probier einen späteren Endzeitpunkt, ein größeres Gebiet oder einen anderen Suchbegriff.`
    : "Keine Vorstellungen in diesem Zeitfenster. Probier einen späteren Endzeitpunkt oder ein größeres Gebiet.";
  const missing = new Set(data.gaps.map((gap) => gap.cinema.id)).size;
  statusLine.replaceChildren(
    showtimes.length === 0 ? nothing : `${showtimes.length} ${showtimes.length === 1 ? "Vorstellung" : "Vorstellungen"}`,
    // Said up here, because without it a short list looks complete.
    ...(missing === 0 ? [] : [" · ", el("a", { href: "#gaps" }, `${missing} ${missing === 1 ? "Kino" : "Kinos"} ohne Daten`)]),
  );
  showAsOf(data);

  results.replaceChildren(...blocks(showtimes, query.date).map(([label, rows]) =>
    el("section", { class: "block" },
      el("h2", {}, label),
      el("ul", {}, rows.map((show) => row(show, sourceNames))),
    ),
  ));
  notes.replaceChildren(...footer(data, sourceNames));
}

function showAsOf(data) {
  const loadedAt = `${dayLabel(berlinDate(data.dataAsOf))}, ${berlinTime(data.dataAsOf)} Uhr`;
  asOfLine.className = data.refreshing ? "asof loading" : "asof";
  asOfLine.textContent = data.refreshing ? `Lädt neue Daten · Stand: ${loadedAt}` : `Daten vom ${loadedAt}`;
  refreshButton.hidden = !data.canRefresh;
  refreshButton.disabled = data.refreshing;
  if (data.refreshing) retryTimer = setTimeout(load, RELOAD_WHILE_LOADING_MS);
}

/** Half-hour blocks in order, e.g. ["20:00–20:30", [...]]. A block on another day gets the day in front. */
function blocks(showtimes, queryDate) {
  const groups = new Map();
  for (const show of showtimes) {
    const [hour, minute] = timeOf(show.start).split(":").map(Number);
    const from = minute < 30 ? 0 : 30;
    const key = `${dateOf(show.start)} ${hour}:${from}`;
    if (!groups.has(key)) {
      const end = from === 0 ? `${String(hour).padStart(2, "0")}:30` : `${String((hour + 1) % 24).padStart(2, "0")}:00`;
      const day = dateOf(show.start) === queryDate ? "" : `${dayLabel(dateOf(show.start))} `;
      groups.set(key, { label: `${day}${String(hour).padStart(2, "0")}:${from === 0 ? "00" : "30"}–${end}`, rows: [] });
    }
    groups.get(key).rows.push(show);
  }
  return [...groups.values()].map((group) => [group.label, group.rows]);
}

function row(show, sourceNames) {
  const title = show.bookingUrl
    ? el("a", { href: show.bookingUrl, target: "_blank", rel: "noopener noreferrer" }, show.film)
    : show.film;
  const version = el("span", { class: `badge v-${show.version.toLowerCase()}`, title: show.rawVersion ?? null },
    show.version === "Unknown" ? "Fassung ?" : show.versionLabel);
  const doubt = show.genreDoubts.length > 0 &&
    el("span", { class: "badge doubt", title: show.genreDoubts.map((reason) => reasonText(reason, sourceNames)).join("; ") }, "Genre?");

  return el("li", { class: "show" },
    el("time", { datetime: show.start }, timeOf(show.start)),
    el("div", { class: "film" }, title),
    el("div", { class: "where" },
      version, show.is3D && el("span", { class: "badge three-d" }, "3D"), doubt,
      el("span", {}, `${show.cinema.name} · ${show.cinema.ortsteil}`),
      show.keptFrom && el("span", { class: "via" }, `Stand ${berlinTime(show.keptFrom)} Uhr`),
      show.fallback && el("span", { class: "via", title: "Die Seite des Kinos hatte keine aktuellen Daten." }, "via berlin.de"),
    ),
  );
}

/** The API's reasons are structured; this phrases them in German. Unknown codes fall back to the English message. */
function reasonText(reason, sourceNames) {
  const sources = reason.sources.map((id) => sourceNames[id] ?? id).join(", ");
  switch (reason.code) {
    case "source_genre": return `Genre „${reason.genre}“ laut ${sources}`;
    case "always_excluded": return "von Hand ausgeschlossen (genre-rules.yaml)";
    case "no_genre": return "keine Quelle nennt ein Genre";
    case "title_mentions": return `der Titel nennt „${reason.term}“, aber keine Quelle das Genre`;
    case "only_berlin_de_genre": return `nur berlin.de nennt ein Genre: „${reason.genre}“`;
    default: return reason.message;
  }
}

function footer(data, sourceNames) {
  const parts = [];
  for (const source of data.sources.filter((s) => s.state !== "current")) {
    const since = source.lastSuccessAt ? `, zuletzt erfolgreich ${dayLabel(berlinDate(source.lastSuccessAt))}, ${berlinTime(source.lastSuccessAt)} Uhr` : "";
    parts.push(el("p", { class: "problem" }, `${source.name}: ${SOURCE_STATE[source.state] ?? source.state}${since}`));
  }
  for (const date of data.missingDates) {
    parts.push(el("p", { class: "problem" }, `Für ${dayLabel(date)} gibt es keine Daten: der Dienst kennt nur heute und morgen.`));
  }
  if (data.gaps.length > 0) {
    const list = details(`Kinos ohne Daten (${new Set(data.gaps.map((gap) => gap.cinema.id)).size})`, gapItems(data.gaps, sourceNames), true);
    list.id = "gaps";
    parts.push(list);
  }
  if (data.kept.length > 0) {
    parts.push(details(`Kinos mit älteren Daten (${new Set(data.kept.map((kept) => kept.cinema.id)).size})`, keptItems(data.kept)));
  }
  if (data.excludedTitles.length > 0) {
    parts.push(details(`Ausgeschlossen (${data.excludedTitles.length})`, data.excludedTitles.map((title) =>
      el("li", {}, el("strong", {}, title.title), ` – ${reasonText(title.reason, sourceNames)} (${title.showings}×)`))));
  }
  if (data.unclearTitles.length > 0) {
    parts.push(details(`Genre unklar, trotzdem angezeigt (${data.unclearTitles.length})`, data.unclearTitles.map((title) =>
      el("li", {}, el("strong", {}, title.title), ` – ${title.reasons.map((reason) => reasonText(reason, sourceNames)).join("; ")}`))));
  }
  parts.push(el("p", {}, el("a", { href: "/api/sources/status" }, "Zustand der Quellen (JSON)")));
  return parts;
}

/** One entry per day and reason, with all its cinemas: in the evening, thirty can share the same one. */
function gapItems(gaps, sourceNames) {
  const groups = new Map();
  for (const gap of gaps) {
    const why = gap.problems.map((problem) => {
      const phrase = CAUSE[problem.cause] ?? KIND[problem.kind];
      const source = sourceNames[problem.source] ?? problem.source;
      return phrase ? phrase(source) : `${source}: ${problem.reason}`;
    }).join("; ");
    const key = `${gap.date} ${why}`;
    if (!groups.has(key)) groups.set(key, { date: gap.date, why, names: [] });
    groups.get(key).names.push(gap.cinema.name);
  }
  return [...groups.values()].map(({ date, why, names }) =>
    el("li", {}, el("strong", {}, `${dayLabel(date)}: ${why}`), ` – ${names.sort((a, b) => a.localeCompare(b, "de")).join(", ")}`));
}

/** Sites stop listing a day before it is over; then the last known showtimes stay, with their time. */
function keptItems(kept) {
  const groups = new Map();
  for (const { cinema, date, loadedAt } of kept) {
    const label = `${dayLabel(date)}: Stand ${dayLabel(berlinDate(loadedAt))}, ${berlinTime(loadedAt)} Uhr`;
    if (!groups.has(label)) groups.set(label, []);
    groups.get(label).push(cinema.name);
  }
  return [...groups].map(([label, names]) => el("li", {}, el("strong", {}, label), ` – ${names.sort((a, b) => a.localeCompare(b, "de")).join(", ")}`));
}

function details(summary, items, open = false) {
  return el("details", { open }, el("summary", {}, summary), el("ul", {}, items));
}

function berlinDate(instant) {
  return new Intl.DateTimeFormat("en-CA", { timeZone: BERLIN }).format(new Date(instant));
}

// ---------------------------------------------------------------- districts for the area filter

async function loadDistricts() {
  try {
    const response = await fetch("/api/cinemas", { headers: { Accept: "application/json" } });
    if (!response.ok) return;
    const { districts } = await response.json();
    const selected = form.area.value;
    for (const district of districts) {
      const group = el("optgroup", { label: district.name });
      group.append(el("option", { value: district.name }, `${district.name} (ganz)`));
      for (const ortsteil of district.ortsteile.filter((name) => name !== district.name)) {
        group.append(el("option", { value: ortsteil }, ortsteil));
      }
      form.area.append(group);
    }
    // A district from a bookmark was added as a loose option before the list was known; drop the duplicate.
    const loose = [...form.area.children].filter((node) => node.tagName === "OPTION" && !["", "inside_ring"].includes(node.value));
    loose.forEach((option) => option.remove());
    choose(form.area, selected, () => selected, (a, b) => canonicalList(a) === canonicalList(b));
    updateFilterSummary();
  } catch {
    // Without the list, "Ganz Berlin" and "Im S-Bahn-Ring" still work.
  }
}

// ---------------------------------------------------------------- wiring

refreshButton.addEventListener("click", startRefresh);

filterToggle.addEventListener("click", () => {
  const open = form.classList.toggle("open");
  filterToggle.setAttribute("aria-expanded", String(open));
});

let searchTimer = null;

form.addEventListener("change", (event) => {
  if (event.target === form.film) return;
  if (event.target === form.date) updateUntilLabel();
  load();
});
form.film.addEventListener("input", () => {
  clearTimeout(searchTimer);
  searchTimer = setTimeout(load, SEARCH_DELAY_MS);
});
form.addEventListener("submit", (event) => {
  event.preventDefault();
  clearTimeout(searchTimer);
  load();
});

// Showings that have started drop out: reload every two minutes, and when the page comes back into view.
setInterval(() => {
  if (!document.hidden) load();
}, RELOAD_EVERY_MS);
document.addEventListener("visibilitychange", () => {
  if (!document.hidden && Date.now() - lastLoaded > RELOAD_EVERY_MS / 2) load();
});

fillForm(paramsFromUrl());
load();
loadDistricts();
