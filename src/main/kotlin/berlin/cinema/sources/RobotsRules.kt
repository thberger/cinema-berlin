package berlin.cinema.sources

import io.ktor.http.Url

/**
 * Pages this service must never request (docs/sources.md §2): the booking hosts, and the `Disallow`
 * rules of the sources' robots.txt for `User-agent: *`, copied verbatim. Booking links are only
 * ever built and shown to people.
 *
 * Every request of the shared client is checked here, redirects included, so a link that turns up
 * in a page can't lead the service onto a forbidden path.
 */
internal object RobotsRules {

    private val blockedHosts: Map<String, String> = mapOf(
        "webticketing3.cinestar.de" to "CineStar's booking host disallows all robots",
        "buchung.uci-kinowelt.de" to "UCI's booking host is only linked, never fetched",
    )

    private val disallowed: Map<String, List<String>> = mapOf(
        "www.cinestar.de" to listOf("/app_dev.php", "/app.php", "/admin"),
        "www.cinemaxx.de" to listOf(
            "/order/", "/buchtickets/", "/login/anmelden", "/login/reset-password",
            "/login/social-confirmation", "/404", "/mein-konto",
        ),
        "www.berlin.de" to listOf(
            "/*/(S(*))", "/kino/_bin/trefferliste.php", "/land/kalender/print/",
            "/land/kalender/qrcode.php", "/presse/pressemitteilungen/index/search/", "/stadtplan",
        ),
    )

    private val disallowedPatterns: Map<String, List<Regex>> = disallowed.mapValues { (_, rules) -> rules.map(::robotsPattern) }

    /** Why [url] must not be requested, or null if it may be. */
    fun violation(url: Url): String? {
        val host = url.host.lowercase()
        blockedHosts[host]?.let { return it }
        val target = url.encodedPathAndQuery
        val rule = disallowed[host].orEmpty().zip(disallowedPatterns[host].orEmpty())
            .firstOrNull { (_, pattern) -> pattern.containsMatchIn(target) }
            ?.first
        return rule?.let { "robots.txt of $host disallows '$it'" }
    }

    /**
     * A robots.txt path rule as a regex: it matches from the start of the path, `*` stands for any
     * characters and a trailing `$` anchors the end (RFC 9309 §2.2.3). Everything else is literal.
     */
    private fun robotsPattern(rule: String): Regex {
        val anchoredAtEnd = rule.endsWith('$')
        val body = rule.removeSuffix("$").split('*').joinToString(".*") { Regex.escape(it) }
        return Regex("^$body" + if (anchoredAtEnd) "$" else "")
    }
}

/** Thrown before a forbidden request is sent; `fetchText` turns it into an [HttpOutcome.Failed]. */
class ForbiddenRequestException(message: String) : IllegalStateException(message)
