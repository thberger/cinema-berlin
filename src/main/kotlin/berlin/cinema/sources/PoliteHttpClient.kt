package berlin.cinema.sources

import berlin.cinema.domain.SourceId
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.http.HttpStatusCode
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Settings of the one HTTP client that all source adapters share (docs/sources.md §8).
 *
 * @property contact how a site operator can reach whoever runs this service (an e-mail address or a
 *   URL), from `SOURCE_CONTACT`. It goes into the User-Agent; berlin.de's robots.txt asks bots to
 *   identify themselves clearly. Never hard-coded, so no personal address ends up in the repo.
 * @property maxRetries retries after the first attempt, for 5xx, 429 and network errors.
 */
data class PoliteHttpConfig(
    val contact: String?,
    val defaultInterval: Duration = 1.seconds,
    val intervalByHost: Map<String, Duration> = mapOf(SourceId.BERLIN_DE.host to 2.seconds),
    val maxRetries: Int = 2,
    val requestTimeout: Duration = 30.seconds,
    val connectTimeout: Duration = 10.seconds,
) {
    val userAgent: String = buildString {
        append("cinema-berlin-bot/0.1 (personal, non-commercial showtimes aggregator")
        contact?.let { append("; contact: ").append(it) }
        append(')')
    }

    fun intervalFor(host: String): Duration = intervalByHost[host.lowercase()] ?: defaultInterval
}

/**
 * Builds the shared client. Each plugin covers one rule:
 * - `UserAgent`: the identifying User-Agent.
 * - `ContentEncoding`: `Accept-Encoding: gzip, deflate`, decompressed transparently.
 * - `HttpTimeout`: no request hangs a refresh forever.
 * - `HttpRequestRetry`: retries 5xx, 429 and network errors (timeouts are `IOException`s too) with
 *   exponential backoff, honouring `Retry-After`. Never 4xx: a 403 from Cloudflare or CinemaxX's
 *   401 is an answer the adapters handle, not a hiccup.
 * - [politeness]: robots.txt check and rate limit for *every* attempt, retries and redirects
 *   included (see there).
 *
 * Deliberately missing: `HttpCache` (UCI sends `max-age` of a year, so the program would freeze;
 * our snapshot is the cache) and `HttpCookies` (only CinemaxX needs cookies and sends its token by
 * hand; a cookie jar would also send cookies to UCI, whose CDN varies on `Cookie`).
 *
 * @param engine CIO in production; tests pass a `MockEngine`.
 */
fun politeHttpClient(
    config: PoliteHttpConfig,
    engine: HttpClientEngine = CIO.create(),
    timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
): HttpClient = HttpClient(engine) {
    expectSuccess = false
    install(UserAgent) { agent = config.userAgent }
    install(ContentEncoding) {
        gzip()
        deflate()
    }
    install(HttpTimeout) {
        requestTimeoutMillis = config.requestTimeout.inWholeMilliseconds
        connectTimeoutMillis = config.connectTimeout.inWholeMilliseconds
        socketTimeoutMillis = config.requestTimeout.inWholeMilliseconds
    }
    install(HttpRequestRetry) {
        retryIf(config.maxRetries) { _, response ->
            response.status.value in 500..599 || response.status == HttpStatusCode.TooManyRequests
        }
        retryOnExceptionIf(config.maxRetries) { _, cause -> cause is IOException }
        exponentialDelay(base = 2.0, baseDelayMs = 1_000, maxDelayMs = 30_000, randomizationMs = 500, respectRetryAfterHeader = true)
    }
    // Installed after HttpRequestRetry on purpose: Send interceptors nest in install order, so this
    // one sits inside the retry loop and runs once per attempt. The built-in redirect handling is
    // outermost, so a redirect target passes through here too.
    install(politeness(HostRateLimiter(config::intervalFor, timeSource)))
}

/**
 * A custom client plugin. `createClientPlugin` with the [Send] hook wraps every network attempt:
 * code before `proceed` runs before the request leaves, and `proceed` sends it on.
 */
private fun politeness(limiter: HostRateLimiter) = createClientPlugin("Politeness") {
    on(Send) { request ->
        val url = request.url.build()
        RobotsRules.violation(url)?.let { throw ForbiddenRequestException("$it: $url") }
        limiter.awaitTurn(url.host)
        proceed(request)
    }
}
