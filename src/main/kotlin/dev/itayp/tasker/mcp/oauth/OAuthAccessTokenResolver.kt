package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.config.AppProperties
import dev.itayp.tasker.jpa.ApiTokenScope
import dev.itayp.tasker.jpa.OAuthTokenKind
import dev.itayp.tasker.repository.OAuthGrantRepository
import dev.itayp.tasker.repository.OAuthTokenRepository
import dev.itayp.tasker.util.CapabilityTokens
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.util.UUID

/** An OAuth access token that passed every check, as the bearer filter needs it. */
data class ResolvedOAuthAccessToken(
    val grantId: UUID,
    val userId: UUID,
    /** The widest API token scope it carries ([ApiTokenScope]), so both kinds map to the same authorities. */
    val scope: String,
)

/**
 * Resolves an OAuth access token on `/mcp` for `ApiTokenAuthenticationFilter`. A token is usable
 * while it's unexpired and not invalidated, its grant is live (not revoked, not lapsed), and the
 * grant is bound to the MCP endpoint (RFC 8707). Unknown, used-up and foreign tokens all come back
 * null, and the caller gets the same 401 either way.
 *
 * Reads the two rows directly rather than through [HashedOAuth2AuthorizationService.findByToken],
 * which assembles the whole authorization; this runs on every MCP request.
 */
open class OAuthAccessTokenResolver(
    private val grants: OAuthGrantRepository,
    private val tokens: OAuthTokenRepository,
    appProperties: AppProperties,
    private val clock: Clock,
) {
    private val mcpResource = appProperties.baseUrl.trimEnd('/') + McpOAuthConfiguration.MCP_PATH

    @Transactional(readOnly = true)
    open fun resolve(rawToken: String): ResolvedOAuthAccessToken? {
        if (!rawToken.startsWith(OpaqueTokenGenerator.ACCESS_PREFIX)) return null
        val now = clock.instant()
        val token = tokens.findByTokenHash(CapabilityTokens.hash(rawToken)) ?: return null
        if (token.kind != OAuthTokenKind.ACCESS.name || token.invalidatedAt != null || !token.expiresAt!!.isAfter(now)) {
            return null
        }
        val grant = grants.findById(requireNotNull(token.grantId)).orElse(null) ?: return null
        if (grant.revokedAt != null || grant.expiresAt?.isAfter(now) == false) return null
        if (grant.resource != null && grant.resource!!.trimEnd('/') != mcpResource) return null
        val scope = widest(token.scope) ?: return null
        return ResolvedOAuthAccessToken(requireNotNull(grant.id), requireNotNull(grant.userId), scope)
    }

    private fun widest(scope: String?): String? {
        val granted = scope?.split(' ')?.toSet().orEmpty()
        return listOf(ApiTokenScope.PLAN, ApiTokenScope.WRITE, ApiTokenScope.READ).firstOrNull { it in granted }
    }
}
