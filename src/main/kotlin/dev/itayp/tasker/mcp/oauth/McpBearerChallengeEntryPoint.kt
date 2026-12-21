package dev.itayp.tasker.mcp.oauth

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.AuthenticationEntryPoint

/**
 * The external chain's 401 while MCP OAuth is on. On `/mcp` it carries the challenge that starts a
 * client's sign-in (MCP authorization, RFC 9728 section 5.1): where the protected resource metadata
 * is, and `error="invalid_token"` when a token was sent but didn't work, which is what makes a
 * client refresh rather than start over. Elsewhere on the chain a plain 401, as before: OAuth
 * tokens are for `/mcp` only, so pointing a REST caller at a sign-in would mislead.
 *
 * No `scope` in the challenge: clients then ask for the metadata's `scopes_supported`, and the user
 * picks the level on the consent page.
 */
class McpBearerChallengeEntryPoint(baseUrl: String) : AuthenticationEntryPoint {

    private val metadataUrl = baseUrl.trimEnd('/') + ProtectedResourceMetadataController.MCP_METADATA_PATH

    override fun commence(request: HttpServletRequest, response: HttpServletResponse, authException: AuthenticationException) {
        if (request.requestURI.removePrefix(request.contextPath) == McpOAuthConfiguration.MCP_PATH) {
            val tokenSent = request.getHeader(HttpHeaders.AUTHORIZATION)?.startsWith("Bearer ", ignoreCase = true) == true
            val challenge = buildString {
                append("Bearer resource_metadata=\"").append(metadataUrl).append('"')
                if (tokenSent) append(", error=\"invalid_token\"")
            }
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge)
        }
        response.sendError(HttpStatus.UNAUTHORIZED.value())
    }
}
