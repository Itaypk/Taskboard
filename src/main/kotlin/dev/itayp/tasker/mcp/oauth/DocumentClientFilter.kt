package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.ratelimit.RateLimiter
import dev.itayp.tasker.security.TaskerPrincipal
import dev.itayp.tasker.util.clientIp
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.http.HttpMethod
import org.springframework.security.authentication.InsufficientAuthenticationException
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.web.filter.OncePerRequestFilter

/**
 * The only way a metadata-document client gets in for the first time: an authorization request from
 * a signed-in user. The `client_id` is a URL the requester picked, and using it makes the server
 * fetch that URL and store a row, so a signed-out browser signs in first, and new documents are
 * limited per client IP and overall. Over the limit nothing is fetched, and the library refuses the
 * client as unknown.
 */
class DocumentClientFilter(
    authorizationEndpoint: String,
    private val clients: McpRegisteredClientRepository,
    private val signIn: AuthenticationEntryPoint,
    private val perIp: RateLimiter,
    private val overall: RateLimiter,
) : OncePerRequestFilter() {

    private val authorization = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, authorizationEndpoint)

    override fun shouldNotFilter(request: HttpServletRequest) = !authorization.matches(request)

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        // More than one client_id is the library's to refuse.
        val clientId = request.getParameterValues(OAuth2ParameterNames.CLIENT_ID)?.singleOrNull()
        if (clientId != null && ClientMetadataDocuments.isDocumentUrl(clientId) && !clients.isKnown(clientId)) {
            if (SecurityContextHolder.getContext().authentication?.principal !is TaskerPrincipal) {
                signIn.commence(request, response, InsufficientAuthenticationException("Sign in to connect a new client"))
                return
            }
            if (perIp.tryConsume(request.clientIp()) && overall.tryConsume(OVERALL)) {
                clients.introduce(clientId)
            } else {
                log.info("Not fetching a new client metadata document (rate limit)")
            }
        }
        chain.doFilter(request, response)
    }

    companion object {
        private const val OVERALL = "all"
        private val log = LoggerFactory.getLogger(DocumentClientFilter::class.java)
    }
}
