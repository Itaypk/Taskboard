package dev.itayp.tasker.mcp.oauth

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpHeaders
import org.springframework.security.authentication.AuthenticationProvider
import org.springframework.security.core.Authentication
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2ErrorCodes
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.web.authentication.AuthenticationConverter

/**
 * Lets a public client (no secret) refresh and revoke. The library authenticates a public client
 * only on a code exchange, where `code_verifier` stands in for a secret; on the refresh grant and
 * at the revocation endpoint it answers `invalid_client`. With no secret to check, naming the
 * client is all a public client can do, so possession of the token is the credential, as OAuth 2.1
 * intends for public clients. A refresh token is bound to its client by the refresh provider, and
 * rotation with replay detection is what keeps a stolen one from being useful for long.
 */
class PublicClientAuthenticationConverter(
    private val revocationEndpoint: String,
) : AuthenticationConverter {

    override fun convert(request: HttpServletRequest): Authentication? {
        val refresh = request.getParameter(OAuth2ParameterNames.GRANT_TYPE) == AuthorizationGrantType.REFRESH_TOKEN.value
        val revocation = request.servletPath == revocationEndpoint || request.requestURI == revocationEndpoint
        if (!refresh && !revocation) return null
        // A client that presents a secret is a confidential one, for the library's own converters.
        if (request.getHeader(HttpHeaders.AUTHORIZATION) != null ||
            request.getParameter(OAuth2ParameterNames.CLIENT_SECRET) != null ||
            request.getParameter(OAuth2ParameterNames.CLIENT_ASSERTION) != null
        ) {
            return null
        }
        val clientIds = request.getParameterValues(OAuth2ParameterNames.CLIENT_ID) ?: return null
        if (clientIds.size != 1 || clientIds[0].isBlank()) throw OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_REQUEST)
        return OAuth2ClientAuthenticationToken(clientIds[0], ClientAuthenticationMethod.NONE, null, mapOf(MARKER to true))
    }

    companion object {
        /** Tells [PublicClientAuthenticationProvider] the token came from this converter, not the PKCE one. */
        const val MARKER = "dev.itayp.tasker.oauth.publicClient"
    }
}

class PublicClientAuthenticationProvider(
    private val clients: RegisteredClientRepository,
) : AuthenticationProvider {

    override fun authenticate(authentication: Authentication): Authentication? {
        val token = authentication as OAuth2ClientAuthenticationToken
        if (token.clientAuthenticationMethod != ClientAuthenticationMethod.NONE ||
            token.additionalParameters[PublicClientAuthenticationConverter.MARKER] != true
        ) {
            return null
        }
        val client = clients.findByClientId(token.principal as String)
            ?.takeIf { ClientAuthenticationMethod.NONE in it.clientAuthenticationMethods }
            ?: throw OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_CLIENT)
        return OAuth2ClientAuthenticationToken(client, ClientAuthenticationMethod.NONE, null)
    }

    override fun supports(authentication: Class<*>): Boolean =
        OAuth2ClientAuthenticationToken::class.java.isAssignableFrom(authentication)
}
