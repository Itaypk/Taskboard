package dev.itayp.tasker.mcp.oauth

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * OAuth for MCP clients (#379, `docs/MCP-OAUTH.md`). Off until tried with real clients (phase 7):
 * with [enabled] false, none of the authorization server's endpoints or metadata exist.
 */
@ConfigurationProperties("tasker.mcp.oauth")
data class McpOAuthProperties(
    val enabled: Boolean = false,
    /**
     * This instance's page in Claude's connector directory, blank when it isn't listed. A listing
     * belongs to one server URL, so only the instance it was submitted for can set this.
     */
    val claudeDirectoryUrl: String = "",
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
    /** Open client registrations allowed per client IP per hour. */
    val registrationsPerIpPerHour: Int = 10,
    /** And from everyone together per day, which bounds the client table. */
    val registrationsPerDay: Int = 500,
    /** Client ID Metadata Document fetches per host per 10 minutes (a cached document needs none). */
    val documentFetchesPerHost: Int = 20,
    /** Metadata documents of clients not seen before, fetched per client IP per hour. */
    val newDocumentClientsPerIpPerHour: Int = 10,
    /** And for everyone together per day. */
    val newDocumentClientsPerDay: Int = 500,
) {
    /** Connecting from the directory means signing in, so a listing is only of use with [enabled]. */
    val listedInClaudeDirectory: Boolean get() = enabled && claudeDirectoryUrl.isNotBlank()
}
