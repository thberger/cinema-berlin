package berlin.cinema.sources

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.request
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException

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

/**
 * Sends a request (GET unless [configure] says otherwise) and returns the body as text, or the failure as a value.
 *
 * Politeness (User-Agent, rate limit per host, retries, timeouts) is configured on the
 * [HttpClient] itself in Phase 3, so adapters don't have to care.
 *
 * Note the explicit `catch (e: CancellationException) { throw e }`: a plain `catch (e: Exception)`
 * would also swallow coroutine cancellation, and a cancelled refresh would keep running.
 */
suspend fun HttpClient.fetchText(url: String, configure: HttpRequestBuilder.() -> Unit = {}): HttpOutcome =
    try {
        val response = request(url, configure)
        val body = response.bodyAsText()
        if (response.status.isSuccess()) {
            HttpOutcome.Ok(response.status, body, response.headers)
        } else {
            HttpOutcome.Failed("HTTP ${response.status.value} from $url", response.status, response.headers)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        HttpOutcome.Failed("${e::class.simpleName ?: "Error"} for $url: ${e.message}")
    }
