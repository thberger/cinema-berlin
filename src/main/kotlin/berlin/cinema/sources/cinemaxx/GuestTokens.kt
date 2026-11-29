package berlin.cinema.sources.cinemaxx

import berlin.cinema.sources.HttpOutcome
import berlin.cinema.sources.fetchText
import io.ktor.client.HttpClient
import io.ktor.client.request.accept
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.parseServerSetCookieHeader
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/** The anonymous guest token, as the value of a `Cookie` request header. */
internal data class GuestToken(val cookieHeader: String, val obtainedAt: Instant)

internal sealed interface TokenResult {
    data class Ok(val token: GuestToken) : TokenResult
    data class Failed(val reason: String) : TokenResult
}

/**
 * Gets and caches the CinemaxX guest token.
 *
 * `POST /api/microservice/auth/token` (no body) answers with the tokens only as `Set-Cookie`
 * headers. We keep them here and send them back by hand, instead of installing Ktor's
 * `HttpCookies` plugin on the shared client: that would also send cookies to other sources.
 *
 * Every cookie of that response goes back, except Cloudflare's own (`__cf_bm`, `__cflb`), which
 * aren't needed and expire long before the token. The two tokens alone were enough on 2026-11-28;
 * since 2026-11-29 the proxy answers 401 unless the `…ExpirationTime` cookies come along too.
 * Sending all of them covers the next cookie of that kind as well.
 *
 * The access token lives 12 h; we reuse it for [reuseFor] (counted with the injected [clock]).
 * The [Mutex] makes sure two concurrent fetches don't both request a token, neither at the start
 * nor when both get a 401 for the same token ([renew]).
 */
internal class GuestTokens(
    private val http: HttpClient,
    private val clock: Clock,
    private val reuseFor: Duration,
) {
    private val mutex = Mutex()
    private var cached: GuestToken? = null

    /** The cached token while it is young enough, otherwise a new one. */
    suspend fun current(): TokenResult = mutex.withLock {
        cached?.takeIf(::isYoung)?.let(TokenResult::Ok) ?: requestNew()
    }

    /**
     * Replaces [rejected] after a 401. If another fetch has already replaced it while this one waited
     * for the lock, its newer token is returned instead of requesting yet another one.
     */
    suspend fun renew(rejected: GuestToken?): TokenResult = mutex.withLock {
        cached?.takeIf { it != rejected && isYoung(it) }?.let(TokenResult::Ok) ?: requestNew()
    }

    private fun isYoung(token: GuestToken): Boolean = clock.now() - token.obtainedAt < reuseFor

    private suspend fun requestNew(): TokenResult {
        cached = null
        val outcome = http.fetchText(TOKEN_URL) {
            method = HttpMethod.Post
            accept(ContentType.Application.Json)
        }
        return when (outcome) {
            is HttpOutcome.Failed -> TokenResult.Failed("CinemaxX guest token: ${outcome.reason}")
            is HttpOutcome.Ok -> tokenFrom(outcome.headers.getAll(HttpHeaders.SetCookie).orEmpty())
        }
    }

    private fun tokenFrom(setCookieHeaders: List<String>): TokenResult {
        // Ktor's parser throws on a malformed header; `runCatching` turns that into null (no suspend call inside).
        val cookies = setCookieHeaders
            .mapNotNull { runCatching { parseServerSetCookieHeader(it) }.getOrNull() }
            .associate { it.name to it.value }
        val missing = TOKEN_COOKIES.filter { cookies[it].isNullOrEmpty() }
        if (missing.isNotEmpty()) return TokenResult.Failed("CinemaxX guest token: response sets no $missing cookie")

        // Values are sent back exactly as received (Ktor's parser defaults to the RAW cookie encoding),
        // in the order of the response; `associate` keeps that order.
        val token = GuestToken(
            cookieHeader = cookies.filterKeys { !it.startsWith(CLOUDFLARE_COOKIE_PREFIX) }
                .entries.joinToString("; ") { (name, value) -> "$name=$value" },
            obtainedAt = clock.now(),
        )
        cached = token
        return TokenResult.Ok(token)
    }

    private companion object {
        const val TOKEN_URL = "$CINEMAXX_BASE_URL/api/microservice/auth/token"

        /** Without both, the response is no usable token; the access token alone gets a 401. */
        val TOKEN_COOKIES = listOf("microservicesToken", "microservicesRefreshToken")

        const val CLOUDFLARE_COOKIE_PREFIX = "__cf"
    }
}
