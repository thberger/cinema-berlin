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
    /** Berlin wall-clock times of the planned refreshes, in order (docs/sources.md §9.1). */
    val refreshAt: List<LocalTime> = DEFAULT_REFRESH_AT,
    /** On-demand refreshes within this time after the last one are ignored. */
    val refreshCooldown: Duration = DEFAULT_REFRESH_COOLDOWN,
    /** Fetch at startup, because the cache is in memory. Turn it off while developing, to spare the sources. */
    val refreshOnStartup: Boolean = true,
    /** How `/mcp` is protected; see [McpAuthConfig]. */
    val mcpAuth: McpAuthConfig = McpAuthConfig.NotConfigured,
    /** Where the showtimes are saved, so they survive a restart. `null`: in memory only. */
    val dataDir: String? = null,
    /** How the web page and the REST API are protected; its secrets stay out of `toString`. */
    val webAuth: WebAuthConfig = WebAuthConfig.Open,
) {

    /**
     * The MCP server's URL: the OAuth resource identifier, the `aud` of its tokens, the Resource
     * Indicator in WorkOS and the URL entered in Claude. All four must be exactly this string.
     */
    val mcpResource: String get() = "$publicBaseUrl/mcp"

    companion object {
        const val DEFAULT_PORT = 8080
        const val MIN_PASSWORD_LENGTH = 12
        const val MIN_SECRET_LENGTH = 32
        /** Every four hours, but not at 2 at night: hardly anyone looks then. */
        val DEFAULT_REFRESH_AT = listOf(6, 10, 14, 18, 22).map { LocalTime(it, 0) }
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
                raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { time ->
                    requireNotNull(LocalTime.Formats.ISO.parseOrNull(time)) { "REFRESH_AT must be times like 06:00,14:00, but was '$raw'" }
                }.distinct().sorted().also { require(it.isNotEmpty()) { "REFRESH_AT must have at least one time, but was '$raw'" } }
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
                // Railway sets the second one by itself when the service has a volume.
                dataDir = env.nonBlank("DATA_DIR") ?: env.nonBlank("RAILWAY_VOLUME_MOUNT_PATH"),
                webAuth = webAuthFrom(env),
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

            return McpAuthConfig.WorkOs(domain, allowedUsersFrom(env, neededBy = "WORKOS_AUTHKIT_DOMAIN"))
        }

        /** WorkOS wins over the password, so the password can stay set while WorkOS is being set up. */
        private fun webAuthFrom(env: Map<String, String>): WebAuthConfig {
            val password = env.nonBlank("WEB_PASSWORD")?.also {
                require(it.length >= MIN_PASSWORD_LENGTH) {
                    "WEB_PASSWORD must have at least $MIN_PASSWORD_LENGTH characters, because the page is on the public internet"
                }
            }
            val clientId = env.nonBlank("WORKOS_CLIENT_ID")
                ?: return password?.let { WebAuthConfig.Password(it) } ?: WebAuthConfig.Open
            val secret = env.nonBlank("SESSION_SECRET")
            require(secret != null && secret.length >= MIN_SECRET_LENGTH) {
                "SESSION_SECRET must be set when WORKOS_CLIENT_ID is, with at least $MIN_SECRET_LENGTH random characters (openssl rand -hex 32)"
            }
            return WebAuthConfig.WorkOs(
                clientId = clientId,
                sessionSecret = secret,
                allowedUsers = allowedUsersFrom(env, neededBy = "WORKOS_CLIENT_ID"),
                refreshUsers = AllowedUsers.Only(entriesOf(env, "REFRESH_USERS")),
            )
        }

        /** One list for both the web login and `/mcp`. Required, so nobody lets everyone in by forgetting it. */
        private fun allowedUsersFrom(env: Map<String, String>, neededBy: String): AllowedUsers {
            val allowed = requireNotNull(env.nonBlank("ALLOWED_USERS")) {
                "ALLOWED_USERS must be set when $neededBy is: WorkOS user IDs (user_…) or e-mails, " +
                    "comma-separated, or * to let in everyone who can sign in"
            }
            if (allowed == "*") return AllowedUsers.Everyone
            return AllowedUsers.Only(entriesOf(env, "ALLOWED_USERS"))
        }

        /** A comma-separated variable as a set; empty if it isn't set. */
        private fun entriesOf(env: Map<String, String>, key: String): Set<String> =
            env.nonBlank(key).orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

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
