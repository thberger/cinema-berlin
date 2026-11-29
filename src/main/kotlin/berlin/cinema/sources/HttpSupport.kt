package berlin.cinema.sources

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.Headers
import io.ktor.http.HttpStatusCode
import io.ktor.http.charset
import io.ktor.http.isSuccess
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.io.readByteArray

/** Result of one HTTP request, as a value instead of an exception. */
sealed interface HttpOutcome {
    data class Ok(val status: HttpStatusCode, val body: String, val headers: Headers) : HttpOutcome

    /**
     * [status] and [headers] are set when the server answered with an error status, and stay
     * null/empty for network errors. Adapters branch on them (e.g. 401 → renew token,
     * 410 → cinema removed) instead of parsing [reason], which is only meant for people.
     */
    data class Failed(
        val reason: String,
        val status: HttpStatusCode? = null,
        val headers: Headers = Headers.Empty,
    ) : HttpOutcome
}

/** Far above the largest response seen (Yorck's `/filme`, 3 MB uncompressed), but a hard stop for a runaway one. */
const val MAX_BODY_BYTES: Long = 16L * 1024 * 1024

/**
 * Sends a request (GET unless [configure] says otherwise) and returns the body as text, or the failure as a value.
 *
 * Politeness (User-Agent, rate limit per host, retries, timeouts, robots.txt) is configured on the
 * [HttpClient] itself ([politeHttpClient]), so adapters don't have to care.
 *
 * `prepareRequest(…).execute { }` streams the body instead of loading it into memory first (the
 * default since Ktor 3), so [maxBodyBytes] really limits what is read.
 *
 * Note the explicit `catch (e: CancellationException) { throw e }`: a plain `catch (e: Exception)`
 * would also swallow coroutine cancellation, and a cancelled refresh would keep running.
 */
suspend fun HttpClient.fetchText(
    url: String,
    maxBodyBytes: Long = MAX_BODY_BYTES,
    configure: HttpRequestBuilder.() -> Unit = {},
): HttpOutcome =
    try {
        prepareRequest(url, configure).execute { response ->
            // `return@execute` leaves only the lambda, with its value as the lambda's result.
            val body = response.textUpTo(maxBodyBytes)
                ?: return@execute HttpOutcome.Failed("response from $url is larger than $maxBodyBytes bytes", response.status, response.headers)
            if (response.status.isSuccess()) {
                HttpOutcome.Ok(response.status, body, response.headers)
            } else {
                HttpOutcome.Failed("HTTP ${response.status.value} from $url", response.status, response.headers)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        HttpOutcome.Failed("${e::class.simpleName ?: "Error"} for $url: ${e.message}")
    }

/** The (decompressed) body in the response's charset, UTF-8 if it names none; null if it exceeds [maxBytes]. */
private suspend fun HttpResponse.textUpTo(maxBytes: Long): String? {
    val bytes = bodyAsChannel().readRemaining(maxBytes + 1).readByteArray()
    return if (bytes.size > maxBytes) null else String(bytes, charset() ?: Charsets.UTF_8)
}
