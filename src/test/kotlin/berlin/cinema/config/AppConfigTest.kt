package berlin.cinema.config

import kotlinx.datetime.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

class AppConfigTest {

    @Test
    fun `defaults apply when nothing is set`() {
        assertEquals(AppConfig(port = 8080, publicBaseUrl = "http://localhost:8080"), AppConfig.fromEnv(emptyMap()))
    }

    @Test
    fun `blank variables count as missing`() {
        val config = AppConfig.fromEnv(mapOf("PORT" to "  ", "PUBLIC_BASE_URL" to ""))

        assertEquals(AppConfig(port = 8080, publicBaseUrl = "http://localhost:8080"), config)
    }

    @Test
    fun `PORT and PUBLIC_BASE_URL are read, trailing slash removed`() {
        val config = AppConfig.fromEnv(mapOf("PORT" to "3000", "PUBLIC_BASE_URL" to "https://cinema.example.org/"))

        assertEquals(AppConfig(port = 3000, publicBaseUrl = "https://cinema.example.org"), config)
    }

    @Test
    fun `invalid PORT fails with a readable message`() {
        val error = assertFailsWith<IllegalArgumentException> { AppConfig.fromEnv(mapOf("PORT" to "eighty")) }

        assertTrue("PORT" in error.message.orEmpty())
    }

    @Test
    fun `PUBLIC_BASE_URL without scheme is rejected`() {
        assertFailsWith<IllegalArgumentException> { AppConfig.fromEnv(mapOf("PUBLIC_BASE_URL" to "cinema.example.org")) }
    }

    @Test
    fun `the refresh settings default to the owner's decisions`() {
        val config = AppConfig.fromEnv(emptyMap())

        assertEquals(listOf(6, 10, 14, 18, 22).map { LocalTime(it, 0) }, config.refreshAt)
        assertEquals(15.minutes, config.refreshCooldown)
        assertTrue(config.refreshOnStartup)
        assertNull(config.sourceContact)
    }

    @Test
    fun `refresh settings and the source contact are read`() {
        val config = AppConfig.fromEnv(
            mapOf(
                "SOURCE_CONTACT" to " ops@example.org ",
                "REFRESH_AT" to "06:30",
                "REFRESH_COOLDOWN_MINUTES" to "0",
                "REFRESH_ON_STARTUP" to "FALSE",
            ),
        )

        assertEquals("ops@example.org", config.sourceContact)
        assertEquals(listOf(LocalTime(6, 30)), config.refreshAt)
        assertEquals(Duration.ZERO, config.refreshCooldown)
        assertFalse(config.refreshOnStartup)
    }

    @Test
    fun `several refresh times are sorted, and one bad one stops the start`() {
        assertEquals(listOf(LocalTime(8, 0), LocalTime(20, 30)), AppConfig.fromEnv(mapOf("REFRESH_AT" to "20:30, 08:00,20:30")).refreshAt)
        for (bad in listOf("8 Uhr", "08:00,25:00", ",")) {
            assertFailsWith<IllegalArgumentException>(bad) { AppConfig.fromEnv(mapOf("REFRESH_AT" to bad)) }
        }
    }

    @Test
    fun `invalid refresh settings fail with a readable message`() {
        mapOf("REFRESH_AT" to "2pm", "REFRESH_COOLDOWN_MINUTES" to "-5", "REFRESH_ON_STARTUP" to "yes").forEach { (key, value) ->
            val error = assertFailsWith<IllegalArgumentException> { AppConfig.fromEnv(mapOf(key to value)) }
            assertTrue(key in error.message.orEmpty(), error.message)
        }
    }

    @Test
    fun `MCP is off without settings, open only on request, and WorkOS-protected with a domain`() {
        assertEquals(McpAuthConfig.NotConfigured, AppConfig.fromEnv(emptyMap()).mcpAuth)
        assertEquals(McpAuthConfig.None, AppConfig.fromEnv(mapOf("MCP_AUTH" to "NONE")).mcpAuth)

        val workOs = AppConfig.fromEnv(
            mapOf("WORKOS_AUTHKIT_DOMAIN" to "https://youthful-ginger-43.authkit.app/", "ALLOWED_USERS" to " user_01ABC , me@example.com,"),
        )
        assertEquals(
            McpAuthConfig.WorkOs("youthful-ginger-43.authkit.app", AllowedUsers.Only(setOf("user_01ABC", "me@example.com"))),
            workOs.mcpAuth,
        )
        val auth = workOs.mcpAuth as McpAuthConfig.WorkOs
        assertEquals("https://youthful-ginger-43.authkit.app/oauth2/jwks", auth.jwksUrl)
        assertEquals("http://localhost:8080/mcp", workOs.mcpResource)
    }

    @Test
    fun `a WorkOS domain without an allowlist stops the start`() {
        val error = assertFailsWith<IllegalArgumentException> { AppConfig.fromEnv(mapOf("WORKOS_AUTHKIT_DOMAIN" to "x.authkit.app")) }
        assertTrue(error.message.orEmpty().startsWith("ALLOWED_USERS must be set"), error.message)

        assertEquals(AllowedUsers.Everyone, (AppConfig.fromEnv(mapOf("WORKOS_AUTHKIT_DOMAIN" to "x.authkit.app", "ALLOWED_USERS" to "*")).mcpAuth as McpAuthConfig.WorkOs).allowedUsers)
    }

    @Test
    fun `unusable MCP settings name the variable`() {
        val cases = mapOf(
            "MCP_AUTH" to mapOf("MCP_AUTH" to "basic"),
            "WORKOS_AUTHKIT_DOMAIN" to mapOf("WORKOS_AUTHKIT_DOMAIN" to "https://x.authkit.app/oauth2", "ALLOWED_USERS" to "*"),
        )
        cases.forEach { (key, env) ->
            val error = assertFailsWith<IllegalArgumentException> { AppConfig.fromEnv(env) }
            assertTrue(key in error.message.orEmpty(), error.message)
        }
    }

    @Test
    fun `the allowlist matches user IDs exactly and e-mails without regard to case`() {
        val allowed = AllowedUsers.Only(setOf("user_01ABC", "Me@Example.com"))

        assertTrue(allowed.allows("user_01ABC", email = null))
        assertFalse(allowed.allows("user_01abc", email = null))
        assertTrue(allowed.allows("user_other", email = "me@example.COM"))
        assertFalse(allowed.allows("user_other", email = "you@example.com"))
    }
}
