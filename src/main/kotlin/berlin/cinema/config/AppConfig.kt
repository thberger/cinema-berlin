package berlin.cinema.config

import kotlinx.datetime.LocalTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Typed application configuration, read once at startup from environment variables.
 *
 * Secrets and domains only ever come from the environment, never from files in the repo.
 */
data class AppConfig(
    val port: Int,
    /** Public URL of this service, without a trailing slash, e.g. `https://cinema.up.railway.app`. */
    val publicBaseUrl: String,
    /** How site operators can reach whoever runs the service (e-mail or URL); goes into the User-Agent. */
    val sourceContact: String? = null,
    /** Berlin wall-clock time of the daily refresh (docs/sources.md §9.1). */
    val refreshAt: LocalTime = DEFAULT_REFRESH_AT,
    /** On-demand refreshes within this time after the last one are ignored. */
    val refreshCooldown: Duration = DEFAULT_REFRESH_COOLDOWN,
    /** Fetch at startup, because the cache is in memory. Turn it off while developing, to spare the sources. */
    val refreshOnStartup: Boolean = true,
    /** How `/mcp` is protected; see [McpAuthConfig]. */
    val mcpAuth: McpAuthConfig = McpAuthConfig.NotConfigured,
    /**
     * The password for the web page and the REST API. `null`: both are open, as before. A secret:
     * it lives only in the environment (Railway variables), never in the repo, and is never logged.
     */
    val webPassword: String? = null,
) {
    /** `toString` of a data class would print the password; this one hides it. */
    override fun toString(): String =
        "AppConfig(port=$port, publicBaseUrl=$publicBaseUrl, mcpAuth=$mcpAuth, webPassword=${if (webPassword == null) "none" else "***"})"

    /**
     * The MCP server's URL: the OAuth resource identifier, the `aud` of its tokens, the Resource
     * Indicator in WorkOS and the URL entered in Claude. All four must be exactly this string.
     */
    val mcpResource: String get() = "$publicBaseUrl/mcp"

    companion object {
        const val DEFAULT_PORT = 8080
        const val MIN_PASSWORD_LENGTH = 12
        val DEFAULT_REFRESH_AT = LocalTime(14, 0)
        val DEFAULT_REFRESH_COOLDOWN = 15.minutes

        /**
         * Builds the configuration from [env].
         *
         * The default argument means production code calls `fromEnv()`, while tests pass a plain
         * `mapOf(...)`. No mocking of `System.getenv` is needed.
         * Invalid values fail fast with a readable message instead of surfacing later as a
         * NumberFormatException deep inside the server.
         */
        fun fromEnv(env: Map<String, String> = System.getenv()): AppConfig {
            val port = env.nonBlank("PORT")
                ?.let { raw ->
                    requireNotNull(raw.toIntOrNull()?.takeIf { it in 1..65_535 }) {
                        "PORT must be a number between 1 and 65535, but was '$raw'"
                    }
                }
                ?: DEFAULT_PORT

            val publicBaseUrl = (env.nonBlank("PUBLIC_BASE_URL") ?: "http://localhost:$port").trimEnd('/')
            require(publicBaseUrl.startsWith("http://") || publicBaseUrl.startsWith("https://")) {
                "PUBLIC_BASE_URL must start with http:// or https://, but was '$publicBaseUrl'"
            }

            val refreshAt = env.nonBlank("REFRESH_AT")?.let { raw ->
                requireNotNull(LocalTime.Formats.ISO.parseOrNull(raw)) { "REFRESH_AT must be a time like 14:00, but was '$raw'" }
            } ?: DEFAULT_REFRESH_AT

            val cooldown = env.nonBlank("REFRESH_COOLDOWN_MINUTES")?.let { raw ->
                requireNotNull(raw.toIntOrNull()?.takeIf { it >= 0 }) {
                    "REFRESH_COOLDOWN_MINUTES must be a whole number of minutes, but was '$raw'"
                }.minutes
            } ?: DEFAULT_REFRESH_COOLDOWN

            val refreshOnStartup = env.nonBlank("REFRESH_ON_STARTUP")?.let { raw ->
                requireNotNull(raw.lowercase().toBooleanStrictOrNull()) { "REFRESH_ON_STARTUP must be true or false, but was '$raw'" }
            } ?: true

            return AppConfig(
                port = port,
                publicBaseUrl = publicBaseUrl,
                sourceContact = env.nonBlank("SOURCE_CONTACT"),
                refreshAt = refreshAt,
                refreshCooldown = cooldown,
                refreshOnStartup = refreshOnStartup,
                mcpAuth = mcpAuthFrom(env),
                webPassword = env.nonBlank("WEB_PASSWORD")?.also {
                    require(it.length >= MIN_PASSWORD_LENGTH) {
                        "WEB_PASSWORD must have at least $MIN_PASSWORD_LENGTH characters, because the page is on the public internet"
                    }
                },
            )
        }

        /**
         * `MCP_AUTH` is `workos` (the default) or `none`. With `workos`, `/mcp` needs
         * `WORKOS_AUTHKIT_DOMAIN`, and then also `ALLOWED_USERS`; without the domain it stays off.
         */
        private fun mcpAuthFrom(env: Map<String, String>): McpAuthConfig {
            val mode = env.nonBlank("MCP_AUTH")?.lowercase() ?: "workos"
            require(mode == "workos" || mode == "none") { "MCP_AUTH must be workos or none, but was '$mode'" }
            if (mode == "none") return McpAuthConfig.None

            // Accept the domain the way the WorkOS dashboard shows it, with or without https://.
            val domain = env.nonBlank("WORKOS_AUTHKIT_DOMAIN")?.removePrefix("https://")?.trimEnd('/')
                ?: return McpAuthConfig.NotConfigured
            require(domain.isNotEmpty() && '/' !in domain && ':' !in domain) {
                "WORKOS_AUTHKIT_DOMAIN must be a host name like youthful-ginger-43.authkit.app, but was '$domain'"
            }

            val allowed = requireNotNull(env.nonBlank("ALLOWED_USERS")) {
                "ALLOWED_USERS must be set when WORKOS_AUTHKIT_DOMAIN is: your WorkOS user ID (user_…) or e-mail, " +
                    "comma-separated, or * to let everyone who can sign in use /mcp"
            }
            val allowedUsers = if (allowed == "*") {
                AllowedUsers.Everyone
            } else {
                AllowedUsers.Only(allowed.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet())
            }
            return McpAuthConfig.WorkOs(domain, allowedUsers)
        }

        /**
         * Treats an empty or whitespace-only variable like a missing one.
         * Hosting dashboards (e.g. Railway) often leave variables defined but empty.
         * This private extension function on Map reads like a built-in method, but nothing
         * outside this file can see it.
         */
        private fun Map<String, String>.nonBlank(key: String): String? =
            this[key]?.trim()?.takeIf { it.isNotEmpty() }
    }
}
