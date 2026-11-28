package berlin.cinema.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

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
}
