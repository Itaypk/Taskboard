package dev.itayp.tasker.mcp.oauth

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * OAuth for MCP clients (#379, `docs/MCP-OAUTH.md`). Off until the consent page and Settings land:
 * with [enabled] false, none of the authorization server's endpoints or metadata exist.
 */
@ConfigurationProperties("tasker.mcp.oauth")
data class McpOAuthProperties(
    val enabled: Boolean = false,
    /** Opaque and looked up on every request, so revoking takes effect at once; this only bounds a leak. */
    val accessTokenLifetime: Duration = Duration.ofHours(1),
    /** A connection lapses after this long without a refresh. */
    val idleLifetime: Duration = Duration.ofDays(30),
    /** And after this long in any case, matching the session's absolute lifetime. */
    val maxLifetime: Duration = Duration.ofDays(365),
    /**
     * How long a refresh token that was just rotated out is still accepted, so a client that
     * refreshes twice at once isn't disconnected. Outside it, presenting one revokes the grant.
     */
    val refreshReuseGrace: Duration = Duration.ofSeconds(10),
)
