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

        assertEquals(LocalTime(14, 0), config.refreshAt)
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
        assertEquals(LocalTime(6, 30), config.refreshAt)
        assertEquals(Duration.ZERO, config.refreshCooldown)
        assertFalse(config.refreshOnStartup)
    }

    @Test
    fun `invalid refresh settings fail with a readable message`() {
        mapOf("REFRESH_AT" to "2pm", "REFRESH_COOLDOWN_MINUTES" to "-5", "REFRESH_ON_STARTUP" to "yes").forEach { (key, value) ->
            val error = assertFailsWith<IllegalArgumentException> { AppConfig.fromEnv(mapOf(key to value)) }
            assertTrue(key in error.message.orEmpty(), error.message)
        }
    }
}
