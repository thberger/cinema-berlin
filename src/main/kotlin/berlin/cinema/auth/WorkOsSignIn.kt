package berlin.cinema.auth

import com.auth0.jwt.JWT
import com.auth0.jwt.exceptions.JWTDecodeException
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.URLBuilder
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

private const val API = "https://api.workos.com/user_management"

/** Who signed in. [email] is null unless WorkOS has verified it: an unverified address proves nothing. */
data class SignedInUser(val userId: String, val email: String?, val workOsSessionId: String?)

/** A plain client for WorkOS. Not the polite one: that is for the cinema sites, with their limits and User-Agent. */
fun workOsHttpClient(): HttpClient = HttpClient(CIO) {
    install(HttpTimeout) {
        connectTimeoutMillis = 5_000
        requestTimeoutMillis = 10_000
    }
}

/**
 * The OAuth steps of a WorkOS sign-in: where to send the browser, and turning the code it comes
 * back with into a user.
 *
 * It uses PKCE: the browser first carries only a hash of a random `verifier`, and the server shows
 * the verifier itself when it redeems the code. A stolen code is useless without it, and no WorkOS
 * API key has to be stored here.
 */
class WorkOsSignIn(private val clientId: String, private val redirectUri: String, private val http: HttpClient) {

    private val log = LoggerFactory.getLogger(WorkOsSignIn::class.java)

    fun authorizeUrl(state: String, verifier: String): String = URLBuilder("$API/authorize").apply {
        parameters.append("response_type", "code")
        parameters.append("client_id", clientId)
        parameters.append("redirect_uri", redirectUri)
        parameters.append("provider", "authkit")
        parameters.append("state", state)
        parameters.append("code_challenge", challengeOf(verifier))
        parameters.append("code_challenge_method", "S256")
    }.buildString()

    /** Null if WorkOS refuses the code or can't be reached. The log never contains the code or a token. */
    suspend fun redeem(code: String, verifier: String): SignedInUser? = try {
        val response = http.post("$API/authenticate") {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(CodeRequest.serializer(), CodeRequest(clientId, code, verifier)))
        }
        if (response.status.isSuccess()) {
            val answer = json.decodeFromString(CodeResponse.serializer(), response.bodyAsText())
            SignedInUser(answer.user.id, answer.user.email.takeIf { answer.user.emailVerified }, sessionIdIn(answer.accessToken))
        } else {
            log.warn("WorkOS refused the sign-in code: HTTP {}", response.status.value)
            null
        }
    } catch (e: CancellationException) {
        throw e // the browser went away; that is not a failed sign-in
    } catch (e: IOException) {
        log.warn("WorkOS can't be reached: {}", e.javaClass.simpleName)
        null
    } catch (e: SerializationException) {
        log.warn("WorkOS answered in an unexpected format")
        null
    }

    /** Ends the session at WorkOS too, so the next sign-in asks again. */
    fun logoutUrl(workOsSessionId: String, returnTo: String): String = URLBuilder("$API/sessions/logout").apply {
        parameters.append("session_id", workOsSessionId)
        parameters.append("return_to", returnTo)
    }.buildString()

    /** Read without a signature check: the token came straight from WorkOS over TLS, and only serves the logout. */
    private fun sessionIdIn(accessToken: String): String? = try {
        JWT.decode(accessToken).getClaim("sid").asString()
    } catch (e: JWTDecodeException) {
        null
    }

    @Serializable
    private data class CodeRequest(
        @SerialName("client_id") val clientId: String,
        val code: String,
        @SerialName("code_verifier") val codeVerifier: String,
        @SerialName("grant_type") val grantType: String = "authorization_code",
    )

    @Serializable
    private data class CodeResponse(val user: User, @SerialName("access_token") val accessToken: String = "")

    @Serializable
    private data class User(val id: String, val email: String? = null, @SerialName("email_verified") val emailVerified: Boolean = false)

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private val random = SecureRandom()

        /** 32 random bytes as text, for `state` and the PKCE verifier. */
        fun randomToken(): String = base64Url(ByteArray(32).also(random::nextBytes))

        fun challengeOf(verifier: String): String = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

        private fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
