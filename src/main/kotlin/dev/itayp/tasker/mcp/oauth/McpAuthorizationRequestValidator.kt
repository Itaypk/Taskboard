package dev.itayp.tasker.mcp.oauth

import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationContext
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationValidator
import org.springframework.web.util.UriComponentsBuilder
import java.util.function.Consumer

/**
 * Checks an authorization request's redirect URI, scope and resource. The library's own checks,
 * with two changes:
 *
 * - **`localhost` redirects match on any port.** The library allows any port only for loopback IP
 *   literals (RFC 8252, section 7.3), and compares `localhost` exactly. Claude Code declares
 *   `http://localhost/callback` and then redirects to an ephemeral port, so without this it can't
 *   connect. RFC 8252 discourages `localhost` (section 8.3), but the client decides, not us.
 * - **The resource (RFC 8707) must be the MCP endpoint**, the only resource these tokens are for.
 *   A request without one is bound to it anyway.
 */
class McpAuthorizationRequestValidator(
    private val mcpResource: String,
) : Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> {

    override fun accept(context: OAuth2AuthorizationCodeRequestAuthenticationContext) {
        if (!isLocalhostRedirectOnAnyPort(context)) {
            OAuth2AuthorizationCodeRequestAuthenticationValidator.DEFAULT_REDIRECT_URI_VALIDATOR.accept(context)
        }
        OAuth2AuthorizationCodeRequestAuthenticationValidator.DEFAULT_SCOPE_VALIDATOR.accept(context)
        validateResource(context)
    }

    private fun isLocalhostRedirectOnAnyPort(context: OAuth2AuthorizationCodeRequestAuthenticationContext): Boolean {
        val requested = context.getAuthentication<OAuth2AuthorizationCodeRequestAuthenticationToken>().redirectUri ?: return false
        val uri = runCatching { UriComponentsBuilder.fromUriString(requested).build() }.getOrNull() ?: return false
        if (uri.scheme != "http" || !uri.host.equals("localhost", ignoreCase = true) || uri.port == -1) return false
        val withoutPort = UriComponentsBuilder.fromUriString(requested).port(-1).build().toUriString()
        return withoutPort in context.registeredClient.redirectUris
    }

    private fun validateResource(context: OAuth2AuthorizationCodeRequestAuthenticationContext) {
        val authentication = context.getAuthentication<OAuth2AuthorizationCodeRequestAuthenticationToken>()
        val resource = authentication.additionalParameters[HashedOAuth2AuthorizationService.RESOURCE] ?: return
        if (resource !is String || resource.trimEnd('/') != mcpResource) {
            val error = OAuth2Error(
                INVALID_TARGET,
                "The only resource here is $mcpResource.",
                "https://www.rfc-editor.org/rfc/rfc8707#section-2",
            )
            throw OAuth2AuthorizationCodeRequestAuthenticationException(error, authentication)
        }
    }

    companion object {
        /** RFC 8707's error code; not among the library's `OAuth2ErrorCodes`. */
        const val INVALID_TARGET = "invalid_target"
    }
}
