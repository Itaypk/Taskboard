package dev.itayp.tasker.mcp.oauth

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.core.Authentication
import org.springframework.security.core.AuthenticationException
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2ErrorCodes
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken
import org.springframework.security.web.DefaultRedirectStrategy
import org.springframework.security.web.authentication.AuthenticationFailureHandler
import org.springframework.security.web.authentication.AuthenticationSuccessHandler
import org.springframework.web.util.UriComponentsBuilder
import org.springframework.web.util.UriUtils

/**
 * The library's authorization responses plus the `iss` parameter (RFC 9207), on success and on
 * error alike. MCP clients on the 2026-07-28 revision validate it against the issuer they
 * discovered, which defeats authorization server mix-up; ChatGPT uses its stable client identity
 * only with servers that send it. The metadata advertises it
 * (`authorization_response_iss_parameter_supported`).
 *
 * The SPA's consent page posts with `Accept: application/json` and gets the redirect as JSON
 * (`{"redirect": "…"}`) to navigate to itself. A native form post can't be used: the hosted CSP's
 * `form-action 'self'` also applies to the redirects that follow a form submission, so the browser
 * would refuse to go on to the app's redirect URI.
 */
class IssuerAuthorizationResponseHandlers(private val issuer: String) {

    private val redirectStrategy = DefaultRedirectStrategy()

    val success = AuthenticationSuccessHandler { request, response, authentication ->
        sendCode(request, response, authentication)
    }

    val failure = AuthenticationFailureHandler { request, response, exception ->
        sendError(request, response, exception)
    }

    private fun sendCode(request: HttpServletRequest, response: HttpServletResponse, authentication: Authentication) {
        val result = authentication as OAuth2AuthorizationCodeRequestAuthenticationToken
        val uri = UriComponentsBuilder.fromUriString(requireNotNull(result.redirectUri))
            .queryParam(OAuth2ParameterNames.CODE, requireNotNull(result.authorizationCode).tokenValue)
        result.state?.takeIf { it.isNotEmpty() }?.let { uri.queryParam(OAuth2ParameterNames.STATE, encode(it)) }
        uri.queryParam(ISS, encode(issuer))
        answer(request, response, uri.build(true).toUriString())
    }

    private fun sendError(request: HttpServletRequest, response: HttpServletResponse, exception: AuthenticationException) {
        val error = (exception as? OAuth2AuthenticationException)?.error
        val requestToken = (exception as? OAuth2AuthorizationCodeRequestAuthenticationException)?.authorizationCodeRequestAuthentication
        val redirectUri = requestToken?.redirectUri
        // No (validated) redirect URI: the error goes to the browser, never to an unchecked address.
        if (error == null || redirectUri.isNullOrEmpty()) {
            if (isBrowserNavigation(request)) {
                redirectStrategy.sendRedirect(request, response, errorPage(error))
            } else {
                response.sendError(HttpStatus.BAD_REQUEST.value(), error?.toString())
            }
            return
        }
        val uri = UriComponentsBuilder.fromUriString(redirectUri).queryParam(OAuth2ParameterNames.ERROR, error.errorCode)
        error.description?.takeIf { it.isNotEmpty() }?.let { uri.queryParam(OAuth2ParameterNames.ERROR_DESCRIPTION, encode(it)) }
        error.uri?.takeIf { it.isNotEmpty() }?.let { uri.queryParam(OAuth2ParameterNames.ERROR_URI, encode(it)) }
        requestToken.state?.takeIf { it.isNotEmpty() }?.let { uri.queryParam(OAuth2ParameterNames.STATE, encode(it)) }
        uri.queryParam(ISS, encode(issuer))
        answer(request, response, uri.build(true).toUriString())
    }

    private fun answer(request: HttpServletRequest, response: HttpServletResponse, location: String) {
        if (!wantsJson(request)) {
            redirectStrategy.sendRedirect(request, response, location)
            return
        }
        response.status = HttpStatus.OK.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = Charsets.UTF_8.name()
        response.writer.write("""{"redirect":"${location.replace("\\", "\\\\").replace("\"", "\\\"")}"}""")
    }

    /** The consent page's own post; the library's GET flow and anything else get a plain redirect. */
    private fun wantsJson(request: HttpServletRequest) =
        request.method == "POST" && request.getHeader("Accept")?.contains(MediaType.APPLICATION_JSON_VALUE) == true

    /**
     * A plain 400 would reach the browser as the SPA's "page not found" (`SpaErrorController`
     * forwards every 4xx there), with nothing saying that the app has to start again.
     */
    private fun isBrowserNavigation(request: HttpServletRequest) =
        request.method == "GET" && request.getHeader("Accept")?.contains(MediaType.TEXT_HTML_VALUE) == true

    /**
     * The consent page, saying what went wrong. An unknown `client_id` is singled out: it's what a
     * client sees after its registration was cleaned up (`McpOAuthCleanupTask`) while it still holds
     * on to it, and the fix is on the client's side.
     */
    private fun errorPage(error: OAuth2Error?): String {
        val unknownClient = error?.description == "OAuth 2.0 Parameter: ${OAuth2ParameterNames.CLIENT_ID}"
        return UriComponentsBuilder.fromPath(CONNECT_PAGE)
            .queryParam(OAuth2ParameterNames.ERROR, if (unknownClient) UNKNOWN_CLIENT else OAuth2ErrorCodes.INVALID_REQUEST)
            .build().toUriString()
    }

    private fun encode(value: String) = UriUtils.encode(value, Charsets.UTF_8)

    companion object {
        const val ISS = "iss"

        /** The consent page's `error` for an authorization naming a client we don't know. */
        const val UNKNOWN_CLIENT = "unknown_client"
    }
}
