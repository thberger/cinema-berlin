package berlin.cinema.config

/**
 * Typed application configuration, read once at startup from environment variables.
 *
 * Later phases add their settings here (source contact, refresh schedule, WorkOS).
 * Secrets and domains only ever come from the environment, never from files in the repo.
 */
data class AppConfig(
    val port: Int,
    /** Public URL of this service, without a trailing slash, e.g. `https://cinema.up.railway.app`. */
    val publicBaseUrl: String,
) {
    companion object {
        const val DEFAULT_PORT = 8080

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

            return AppConfig(port = port, publicBaseUrl = publicBaseUrl)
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
