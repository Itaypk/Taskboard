package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.util.CapabilityTokens
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.OAuth2AccessToken
import org.springframework.security.oauth2.core.OAuth2RefreshToken
import org.springframework.security.oauth2.core.OAuth2Token
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator
import java.time.Clock
import java.time.Instant

/**
 * Opaque access and refresh tokens: 256 random bits each, with a prefix that says what they are
 * (`blf_` is an API token), so the bearer filter can tell the kinds apart without a lookup.
 *
 * Replaces the library's generators for two reasons: they'd store a refresh token's value as is
 * (we store hashes, see [HashedOAuth2AuthorizationService]), and the stock refresh generator issues
 * none to a public client, which every MCP client is. Rotation plus replay detection is what makes
 * a public client's refresh token safe (OAuth 2.1, RFC 9700).
 *
 * A refresh token expires after [McpOAuthProperties.idleLifetime], and never past the grant's
 * [McpOAuthProperties.maxLifetime], so a connection that's used every day still ends after a year.
 */
class OpaqueTokenGenerator(
    private val properties: McpOAuthProperties,
    private val clock: Clock,
) : OAuth2TokenGenerator<OAuth2Token> {

    override fun generate(context: OAuth2TokenContext): OAuth2Token? {
        val now = clock.instant()
        val grantEnd = grantCreatedAt(context, now).plus(properties.maxLifetime)
        return when (context.tokenType) {
            OAuth2TokenType.ACCESS_TOKEN -> OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER,
                ACCESS_PREFIX + CapabilityTokens.generate(),
                now,
                minOf(now.plus(properties.accessTokenLifetime), grantEnd),
                context.authorizedScopes,
            )
            OAuth2TokenType.REFRESH_TOKEN -> {
                val grantType = context.authorizationGrantType
                if (grantType != AuthorizationGrantType.AUTHORIZATION_CODE &&
                    grantType != AuthorizationGrantType.REFRESH_TOKEN
                ) {
                    return null
                }
                OAuth2RefreshToken(
                    REFRESH_PREFIX + CapabilityTokens.generate(),
                    now,
                    minOf(now.plus(properties.idleLifetime), grantEnd),
                )
            }
            else -> null
        }
    }

    private fun grantCreatedAt(context: OAuth2TokenContext, now: Instant): Instant =
        context.getAuthorization()?.getAttribute<Instant>(HashedOAuth2AuthorizationService.GRANT_CREATED_AT) ?: now

    companion object {
        const val ACCESS_PREFIX = "blo_"
        const val REFRESH_PREFIX = "blr_"
    }
}
