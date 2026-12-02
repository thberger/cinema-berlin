package berlin.cinema.auth

import berlin.cinema.config.AppConfig
import berlin.cinema.module
import berlin.cinema.testsupport.fakeSources
import berlin.cinema.testsupport.testCatalog
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class WebLoginTest {

    private val password = "correct horse battery"

    private fun withApp(env: Map<String, String> = mapOf("WEB_PASSWORD" to password), block: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            application { module(AppConfig.fromEnv(mapOf("REFRESH_ON_STARTUP" to "false") + env), testCatalog, fakeSources()) }
            block()
        }

    /** Keeps cookies like a browser, but shows redirects instead of following them. */
    private fun ApplicationTestBuilder.browser() = createClient {
        install(HttpCookies)
        followRedirects = false
    }

    private suspend fun ApplicationTestBuilder.logIn(client: io.ktor.client.HttpClient, with: String, next: String = "/") =
        client.submitForm("/login", parameters { append("password", with); append("next", next) })

    @Test
    fun `without WEB_PASSWORD everything stays open`() = withApp(env = emptyMap()) {
        assertEquals(HttpStatusCode.OK, client.get("/api/cinemas").status)
        assertEquals(HttpStatusCode.OK, client.get("/").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/login").status)
    }

    @Test
    fun `with a password, the page sends you to the login and the API answers 401`() = withApp {
        val browser = browser()

        val page = browser.get("/?area=inside_ring")
        assertEquals(HttpStatusCode.Found, page.status)
        assertEquals("/login?next=%2F%3Farea%3Dinside_ring", page.headers[HttpHeaders.Location])

        assertEquals(HttpStatusCode.Unauthorized, browser.get("/api/showtimes").status)
        assertEquals(HttpStatusCode.Unauthorized, browser.get("/api/cinemas").status)
    }

    @Test
    fun `what the login page needs, health and mcp stay reachable`() = withApp {
        val login = client.get("/login?next=/%3Farea%3Dall")
        assertEquals(HttpStatusCode.OK, login.status)
        assertTrue("""name="next" value="/?area=all"""" in login.bodyAsText())
        assertTrue("default-src 'none'" in login.headers["Content-Security-Policy"].orEmpty())

        for (file in listOf("/app.css", "/app.js", "/favicon.svg", "/health")) {
            assertEquals(HttpStatusCode.OK, client.get(file).status, file)
        }
        // /mcp has its own protection (here: switched off), not the web password.
        assertEquals(HttpStatusCode.ServiceUnavailable, client.get("/mcp") { header(HttpHeaders.Host, "localhost") }.status)
    }

    @Test
    fun `the right password opens page and API, and takes you back where you were`() = withApp {
        val browser = browser()

        val login = logIn(browser, with = password, next = "/?area=inside_ring")
        assertEquals(HttpStatusCode.Found, login.status)
        assertEquals("/?area=inside_ring", login.headers[HttpHeaders.Location])
        val cookie = login.headers[HttpHeaders.SetCookie].orEmpty()
        assertTrue("HttpOnly" in cookie && "SameSite=Lax" in cookie && "Max-Age=2592000" in cookie, cookie)

        assertEquals(HttpStatusCode.OK, browser.get("/").status)
        assertEquals(HttpStatusCode.OK, browser.get("/api/cinemas").status)
        // No data in this test: 503 means "past the login".
        assertEquals(HttpStatusCode.ServiceUnavailable, browser.get("/api/showtimes").status)

        browser.get("/logout")
        assertEquals(HttpStatusCode.Unauthorized, browser.get("/api/cinemas").status)
    }

    @Test
    fun `a wrong password shows the form again with a message, and sets no cookie`() = withApp {
        val browser = browser()

        val failed = logIn(browser, with = "wrong password!")

        assertEquals(HttpStatusCode.Unauthorized, failed.status)
        assertTrue("Das Passwort stimmt nicht." in failed.bodyAsText())
        assertEquals(null, failed.headers[HttpHeaders.SetCookie])
        assertEquals(HttpStatusCode.Unauthorized, browser.get("/api/cinemas").status)
    }

    @Test
    fun `a forged cookie is ignored`() = withApp {
        val response = client.get("/api/cinemas") { header(HttpHeaders.Cookie, "kino_session=loggedInAt%3D%2523l0") }

        assertEquals(HttpStatusCode.Unauthorized, response.status)
    }

    @Test
    fun `the login never redirects to another site`() {
        assertEquals("/?a=1", safeNext("/?a=1"))
        listOf("//evil.example", "https://evil.example", "/\\evil.example", "/\t/evil.example", "evil", null).forEach { assertEquals("/", safeNext(it), "$it") }
    }

    @Test
    fun `a short password stops the start, and the config never prints it`() {
        assertFailsWith<IllegalArgumentException> { AppConfig.fromEnv(mapOf("WEB_PASSWORD" to "short")) }
        assertTrue(password !in AppConfig.fromEnv(mapOf("WEB_PASSWORD" to password)).toString())
    }
}
