package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.ratelimit.RateLimiter
import dev.itayp.tasker.util.clientIp
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.core.convert.converter.Converter
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2ErrorCodes
import org.springframework.security.oauth2.server.authorization.OAuth2ClientRegistration
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientRegistrationAuthenticationContext
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientRegistrationAuthenticationToken
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.web.filter.OncePerRequestFilter
import java.security.SecureRandom
import java.time.Clock
import java.util.Base64
import java.util.UUID
import java.util.function.Consumer

// Open dynamic client registration (RFC 7591) at `/oauth2/register`, for clients that don't use a
// Client ID Metadata Document yet (MCP Inspector, older clients). Anyone may register, so a
// registration buys nothing by itself: the user still signs in and consents, and a client that
// never gets a grant is deleted after a day (`McpOAuthCleanupTask`).

/**
 * Checks a registration request. Replaces the library's validator, which refuses any `scope`
 * (clients send one; we ignore it, since every client may ask for all three and the user decides).
 *
 * Everything registered is a public client: a request for a secret-based auth method gets `none`
 * back rather than an error (RFC 7591 lets the server replace requested values), since every MCP
 * client we target is public anyway.
 */
object McpClientRegistrationValidator : Consumer<OAuth2ClientRegistrationAuthenticationContext> {

    private const val INVALID_CLIENT_METADATA = "invalid_client_metadata"

    override fun accept(context: OAuth2ClientRegistrationAuthenticationContext) {
        val registration = context.getAuthentication<OAuth2ClientRegistrationAuthenticationToken>().clientRegistration
        RedirectUriRules.problem(registration.redirectUris)?.let { throw error(OAuth2ErrorCodes.INVALID_REDIRECT_URI, it) }
        registration.grantTypes?.takeIf { it.isNotEmpty() }?.let { grantTypes ->
            if ("authorization_code" !in grantTypes) throw error(INVALID_CLIENT_METADATA, "grant_types must include authorization_code")
        }
        registration.responseTypes?.takeIf { it.isNotEmpty() }?.let { responseTypes ->
            if ("code" !in responseTypes) throw error(INVALID_CLIENT_METADATA, "response_types must include code")
        }
    }

    private fun error(code: String, description: String) =
        OAuth2AuthenticationException(OAuth2Error(code, "Invalid client registration: $description", null))
}

/**
 * Turns an accepted registration into a client with our policy ([McpRegisteredClientRepository.withPolicy]),
 * keeping only its name and redirect URIs. The response then echoes that policy: no secret,
 * `none`, the code and refresh grants, and all three scopes.
 */
class McpClientRegistrationConverter(
    private val clients: McpRegisteredClientRepository,
    private val clock: Clock,
) : Converter<OAuth2ClientRegistration, RegisteredClient> {

    private val random = SecureRandom()

    override fun convert(registration: OAuth2ClientRegistration): RegisteredClient = clients.withPolicy(
        id = UUID.randomUUID().toString(),
        clientId = newClientId(),
        issuedAt = clock.instant(),
        clientName = registration.clientName?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_NAME_LENGTH),
        redirectUris = registration.redirectUris.orEmpty(),
    )

    /** Not a secret (public clients have none), just unguessable enough not to collide. */
    private fun newClientId(): String {
        val bytes = ByteArray(24).also(random::nextBytes)
        return CLIENT_ID_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    companion object {
        /** Never `https://`, so a generated id can't be taken for a metadata document URL. */
        const val CLIENT_ID_PREFIX = "mcp_"
        private const val MAX_NAME_LENGTH = 200
    }
}

/**
 * Limits registrations per client IP and overall, so open registration can't fill the client
 * table. Sits ahead of the library's registration filter, and matches the path the way that filter
 * does (decoded), so every request it would serve is counted. A refusal is a `429` in the RFC 7591
 * error shape.
 */
class ClientRegistrationRateLimitFilter(
    registrationEndpoint: String,
    private val perIp: RateLimiter,
    private val overall: RateLimiter,
) : OncePerRequestFilter() {

    private val registration = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, registrationEndpoint)

    override fun shouldNotFilter(request: HttpServletRequest) = !registration.matches(request)

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        if (perIp.tryConsume(request.clientIp()) && overall.tryConsume(OVERALL)) {
            chain.doFilter(request, response)
            return
        }
        log.info("Refused a client registration (rate limit)")
        response.status = HttpStatus.TOO_MANY_REQUESTS.value()
        response.setHeader("Retry-After", "3600")
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.writer.write(
            """{"error":"invalid_request","error_description":"Too many client registrations. Try again later."}""",
        )
    }

    companion object {
        private const val OVERALL = "all"
        private val log = LoggerFactory.getLogger(ClientRegistrationRateLimitFilter::class.java)
    }
}
