package berlin.cinema.auth

import berlin.cinema.config.AppConfig
import berlin.cinema.module
import berlin.cinema.testsupport.TestTokens
import berlin.cinema.testsupport.fakeSources
import berlin.cinema.testsupport.mockHttpClient
import berlin.cinema.testsupport.testCatalog
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.Url
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The web sign-in with a fake WorkOS: no network, and the test plays the browser. */
class WorkOsLoginTest {

    private val secret = "0123456789abcdef0123456789abcdef"
    private val env = mapOf(
        "REFRESH_ON_STARTUP" to "false",
        "WORKOS_CLIENT_ID" to "client_test",
        "SESSION_SECRET" to secret,
        "ALLOWED_USERS" to "*",
    )

    /** What the fake WorkOS was asked to redeem. */
    private val redeemed = mutableListOf<JsonObject>()

    private var workOsDown = false
    private var emailVerified = true

    private fun fakeWorkOs(): HttpClient = mockHttpClient { request ->
        assertEquals("https://api.workos.com/user_management/authenticate", request.url.toString())
        if (workOsDown) throw IOException("no route to host")
        val body = Json.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
        redeemed += body
        if (body.getValue("code").jsonPrimitive.content != "good-code") return@mockHttpClient respond("{}", HttpStatusCode.BadRequest)
        val token = TestTokens.token(claims = mapOf("sid" to "session_1"))
        respond("""{"user":{"id":"user_1","email":"Anna@example.com","email_verified":$emailVerified},"access_token":"$token","refresh_token":"x"}""")
    }

    private fun withApp(extra: Map<String, String> = emptyMap(), block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { module(AppConfig.fromEnv(env + extra), testCatalog, fakeSources(), jwks = { TestTokens.jwks }, workOsHttp = ::fakeWorkOs) }
        block()
    }

    private fun ApplicationTestBuilder.browser() = createClient {
        install(HttpCookies)
        followRedirects = false
    }

    private fun HttpResponse.location() = headers[HttpHeaders.Location].orEmpty()

    /** Starts a sign-in and returns the parameters the browser carries to WorkOS. */
    private suspend fun HttpClient.start(next: String = "/"): Parameters =
        Url(get("/auth/start?next=$next").location()).parameters

    private suspend fun HttpClient.comeBack(state: String?, code: String = "good-code") =
        get("/auth/callback?code=$code&state=$state")

    @Test
    fun `the login page offers the sign-in, which goes to WorkOS with a hash of the secret verifier`() = withApp {
        val browser = browser()
        assertTrue("/auth/start?next=%2F%3Farea%3Dall" in browser.get("/login?next=/%3Farea%3Dall").bodyAsText())

        val start = Url(browser.get("/auth/start").location())
        assertEquals("api.workos.com/user_management/authorize", start.host + start.encodedPath)
        assertEquals("client_test", start.parameters["client_id"])
        assertEquals("authkit", start.parameters["provider"])
        assertEquals("http://localhost:8080/auth/callback", start.parameters["redirect_uri"])
        assertEquals("S256", start.parameters["code_challenge_method"])

        browser.comeBack(start.parameters["state"])
        val request = redeemed.single()
        assertEquals(setOf("client_id", "code", "code_verifier", "grant_type"), request.keys, "no API key is sent")
        assertEquals(start.parameters["code_challenge"], WorkOsSignIn.challengeOf(request.getValue("code_verifier").jsonPrimitive.content))
    }

    @Test
    fun `signing in opens page and API and takes you back where you were`() = withApp {
        val browser = browser()
        assertEquals(HttpStatusCode.Unauthorized, browser.get("/api/cinemas").status)
        assertEquals("/login?next=%2F", browser.get("/").location())

        val back = browser.comeBack(browser.start(next = "%2F%3Farea%3Dall")["state"])

        assertEquals("/?area=all", back.location())
        val cookie = back.headers.getAll(HttpHeaders.SetCookie).orEmpty().single { it.startsWith("kino_user=") }
        assertTrue("HttpOnly" in cookie && "SameSite=Lax" in cookie, cookie)
        assertFalse("user_1" in cookie || "example.com" in cookie, "the cookie is encrypted")
        assertEquals(HttpStatusCode.OK, browser.get("/api/cinemas").status)
        assertTrue("""href="/logout"""" in browser.get("/").bodyAsText())
    }

    @Test
    fun `logging out ends the session here and at WorkOS`() = withApp {
        val browser = browser()
        browser.comeBack(browser.start()["state"])

        val logout = Url(browser.get("/logout").location())

        assertEquals("/user_management/sessions/logout", logout.encodedPath)
        assertEquals("session_1", logout.parameters["session_id"])
        assertEquals("http://localhost:8080/login", logout.parameters["return_to"])
        assertEquals(HttpStatusCode.Unauthorized, browser.get("/api/cinemas").status)
    }

    @Test
    fun `an answer this browser did not ask for is refused before WorkOS is contacted`() = withApp {
        val victim = browser()
        val attackersState = browser().start()["state"]

        assertEquals(HttpStatusCode.BadRequest, victim.comeBack(attackersState).status, "no sign-in started")
        victim.start()
        assertEquals(HttpStatusCode.BadRequest, victim.comeBack(attackersState).status, "another browser's state")
        assertEquals(emptyList(), redeemed)
    }

    @Test
    fun `an answer can be used once only`() = withApp {
        val browser = browser()
        val state = browser.start()["state"]
        assertEquals(HttpStatusCode.Found, browser.comeBack(state).status)

        assertEquals(HttpStatusCode.BadRequest, browser.comeBack(state).status)
    }

    @Test
    fun `a refused code, a broken connection and a cancelled sign-in each end at the login page`() = withApp {
        val browser = browser()
        assertEquals(HttpStatusCode.BadGateway, browser.comeBack(browser.start()["state"], code = "bad-code").status)

        val cancelled = browser.get("/auth/callback?error=access_denied&state=${browser.start()["state"]}")
        assertEquals(HttpStatusCode.BadRequest, cancelled.status)
        assertTrue("Die Anmeldung hat nicht geklappt" in cancelled.bodyAsText())

        workOsDown = true
        assertEquals(HttpStatusCode.BadGateway, browser.comeBack(browser.start()["state"]).status)
        assertEquals(HttpStatusCode.Unauthorized, browser.get("/api/cinemas").status)
    }

    @Test
    fun `the allowlist matches the user id or a verified e-mail, and nobody else gets in`() {
        withApp(mapOf("ALLOWED_USERS" to "user_1")) { assertEquals(HttpStatusCode.Found, browser().run { comeBack(start()["state"]) }.status) }
        withApp(mapOf("ALLOWED_USERS" to "anna@example.com")) { assertEquals(HttpStatusCode.Found, browser().run { comeBack(start()["state"]) }.status) }
        withApp(mapOf("ALLOWED_USERS" to "user_2")) { assertEquals(HttpStatusCode.Forbidden, browser().run { comeBack(start()["state"]) }.status) }

        emailVerified = false
        withApp(mapOf("ALLOWED_USERS" to "anna@example.com")) { assertEquals(HttpStatusCode.Forbidden, browser().run { comeBack(start()["state"]) }.status) }
    }

    @Test
    fun `the password no longer works once WorkOS is configured`() = withApp(mapOf("WEB_PASSWORD" to "correct horse battery")) {
        val page = client.get("/login").bodyAsText()

        assertFalse("type=\"password\"" in page)
        assertEquals(HttpStatusCode.MethodNotAllowed, client.post("/login").status)
    }

    @Test
    fun `only listed users may start a refresh`() {
        suspend fun HttpClient.signIn() = apply { comeBack(start()["state"]) }

        withApp { // nobody is listed
            assertEquals(HttpStatusCode.Forbidden, browser().signIn().post("/api/refresh").status)
        }
        withApp(mapOf("REFRESH_USERS" to "user_2")) {
            assertEquals(HttpStatusCode.Forbidden, browser().signIn().post("/api/refresh").status)
        }
        withApp(mapOf("REFRESH_USERS" to "user_2, user_1")) {
            assertEquals(HttpStatusCode.Unauthorized, browser().post("/api/refresh").status, "not signed in")
            val browser = browser().signIn()
            assertEquals(HttpStatusCode.Accepted, browser.post("/api/refresh").status)
        }
    }

    @Test
    fun `being allowed to refresh is not being allowed in`() = withApp(mapOf("ALLOWED_USERS" to "user_2", "REFRESH_USERS" to "user_1")) {
        val browser = browser()
        assertEquals(HttpStatusCode.Forbidden, browser.comeBack(browser.start()["state"]).status)
        assertEquals(HttpStatusCode.Unauthorized, browser.post("/api/refresh").status)
    }

    @Test
    fun `the web sign-in and the OAuth of mcp work side by side`() =
        withApp(mapOf("WORKOS_AUTHKIT_DOMAIN" to TestTokens.DOMAIN)) {
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/cinemas").status)
            val mcp = client.post("/mcp") { header(HttpHeaders.Host, "localhost") }
            assertEquals(HttpStatusCode.Unauthorized, mcp.status)
            assertNotNull(mcp.headers[HttpHeaders.WWWAuthenticate])

            val browser = browser()
            browser.comeBack(browser.start()["state"])
            assertEquals(HttpStatusCode.OK, browser.get("/api/cinemas").status)
            // A web cookie is not an MCP token.
            assertEquals(HttpStatusCode.Unauthorized, browser.post("/mcp") { header(HttpHeaders.Host, "localhost") }.status)
        }

    @Test
    fun `missing settings stop the start, and secrets never show up in text`() {
        val noSecret = assertFailsWith<IllegalArgumentException> { AppConfig.fromEnv(env - "SESSION_SECRET") }
        assertTrue("SESSION_SECRET" in noSecret.message.orEmpty())
        assertFailsWith<IllegalArgumentException> { AppConfig.fromEnv(env + ("SESSION_SECRET" to "short")) }
        val noList = assertFailsWith<IllegalArgumentException> { AppConfig.fromEnv(env - "ALLOWED_USERS") }
        assertTrue("ALLOWED_USERS must be set when WORKOS_CLIENT_ID is" in noList.message.orEmpty())
        assertFalse(secret in AppConfig.fromEnv(env).toString())
    }
}
