package berlin.cinema.config

/**
 * How `/mcp` is protected. A sealed hierarchy instead of a few nullable settings: every state the
 * configuration can be in has a name, and code that handles it must handle each one (`when` is
 * checked for exhaustiveness by the compiler).
 */
sealed interface McpAuthConfig {

    /** `MCP_AUTH=none`: no authentication at all. For local development and the demo server only. */
    data object None : McpAuthConfig

    /** Neither `MCP_AUTH=none` nor a WorkOS domain: `/mcp` is switched off (503), never open by accident. */
    data object NotConfigured : McpAuthConfig

    /**
     * `/mcp` is an OAuth 2.1 resource server; WorkOS AuthKit issues the access tokens.
     *
     * @param authkitDomain the AuthKit domain, host only, e.g. `youthful-ginger-43.authkit.app`.
     */
    data class WorkOs(val authkitDomain: String, val allowedUsers: AllowedUsers) : McpAuthConfig {
        /** The tokens' `iss`, and the authorization server named in the resource metadata. */
        val issuer: String get() = "https://$authkitDomain"

        /** Where AuthKit publishes the public keys that sign its tokens. */
        val jwksUrl: String get() = "$issuer/oauth2/jwks"
    }
}

/**
 * Who may use `/mcp` once signed in. Anyone who can create an AuthKit account gets a valid token,
 * so a token alone proves nothing about being the owner: the allowlist does.
 */
sealed interface AllowedUsers {
    /** @param email the token's `email` claim, present only with a WorkOS JWT template that adds it. */
    fun allows(userId: String, email: String?): Boolean

    /** `ALLOWED_USERS=*`: every user who can sign in with AuthKit. */
    data object Everyone : AllowedUsers {
        override fun allows(userId: String, email: String?) = true
    }

    /** WorkOS user IDs (`user_…`) and e-mail addresses; e-mails compared without regard to case. */
    data class Only(val entries: Set<String>) : AllowedUsers {
        private val normalized = entries.map { if ('@' in it) it.lowercase() else it }.toSet()

        override fun allows(userId: String, email: String?) =
            userId in normalized || (email != null && email.lowercase() in normalized)
    }
}
