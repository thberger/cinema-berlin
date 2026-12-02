package berlin.cinema.config

/** How the web page and the REST API are protected. `/mcp` has its own setting, [McpAuthConfig]. */
sealed interface WebAuthConfig {

    /** Neither WorkOS nor a password is configured: everyone can read the page and the API. */
    data object Open : WebAuthConfig

    /** One shared password (`WEB_PASSWORD`). Only used while WorkOS isn't configured. */
    data class Password(val password: String) : WebAuthConfig {
        override fun toString() = "Password(***)"
    }

    /**
     * Personal sign-in with WorkOS AuthKit.
     *
     * @param clientId the WorkOS client ID (`client_…`). Public, not a secret.
     * @param sessionSecret protects the login cookie. A secret: never logged, never in the repo.
     */
    data class WorkOs(val clientId: String, val sessionSecret: String, val allowedUsers: AllowedUsers) : WebAuthConfig {
        override fun toString() = "WorkOs(clientId=$clientId, sessionSecret=***, allowedUsers=$allowedUsers)"
    }
}
