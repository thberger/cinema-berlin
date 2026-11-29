package berlin.cinema.testsupport

import com.auth0.jwk.Jwk
import com.auth0.jwk.JwkProvider
import com.auth0.jwk.SigningKeyNotFoundException
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Base64
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.toJavaDuration

/**
 * Access tokens the way WorkOS AuthKit signs them, with a key made up for the tests, and a JWKS
 * that serves its public half. No network: [jwks] answers from memory.
 */
object TestTokens {
    const val DOMAIN = "test-env.authkit.app"
    const val ISSUER = "https://$DOMAIN"
    const val KEY_ID = "test-key"

    private val keys: KeyPair = rsaKeys()

    /** Signs with a key the JWKS doesn't know about, under the same key ID: a forged token. */
    private val foreignKeys: KeyPair = rsaKeys()

    val jwks: JwkProvider = JwkProvider { keyId ->
        if (keyId != KEY_ID) throw SigningKeyNotFoundException("no key $keyId", null)
        val public = keys.public as RSAPublicKey
        Jwk.fromValues(
            mapOf(
                "kid" to KEY_ID,
                "kty" to "RSA",
                "alg" to "RS256",
                "use" to "sig",
                "n" to base64Url(public.modulus),
                "e" to base64Url(public.publicExponent),
            ),
        )
    }

    fun token(
        subject: String = "user_owner",
        audience: String = "http://localhost:8080/mcp",
        issuer: String = ISSUER,
        expiresIn: Duration = 5.minutes,
        claims: Map<String, String> = emptyMap(),
        forged: Boolean = false,
    ): String {
        val pair = if (forged) foreignKeys else keys
        val now = Instant.now()
        return JWT.create()
            .withKeyId(KEY_ID)
            .withIssuer(issuer)
            .withAudience(audience)
            .withSubject(subject)
            .withIssuedAt(now)
            .withExpiresAt(now.plus(expiresIn.toJavaDuration()))
            .apply { claims.forEach { (name, value) -> withClaim(name, value) } }
            .sign(Algorithm.RSA256(pair.public as RSAPublicKey, pair.private as RSAPrivateKey))
    }

    private fun rsaKeys(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    /** JWK numbers are unsigned big-endian bytes in base64url; BigInteger may add a leading sign byte. */
    private fun base64Url(number: BigInteger): String {
        val bytes = number.toByteArray().let { if (it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
