package dev.itayp.tasker.security

import dev.itayp.tasker.jpa.ApiTokenScope
import dev.itayp.tasker.mcp.oauth.OAuthAccessTokenResolver
import dev.itayp.tasker.service.ApiTokenService
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Authenticates `Authorization: Bearer <token>` against the `api_token` table for the external API.
 *
 * Installs the very same [TaskerPrincipal] the session flows use, so every downstream
 * `BoardMembershipService.requireMember` check and the per-user rate limiter keep working
 * unchanged — a token-authenticated request is indistinguishable from a session one below the
 * security layer. What differs is the granted authorities: every valid token gets `EXTERNAL_READ`,
 * a write- or plan-scoped one adds `EXTERNAL_WRITE`, and only a plan-scoped one adds `EXTERNAL_PLAN`
 * (see [ApiTokenScope]).
 *
 * On `/mcp` only, an OAuth access token (#379, `docs/MCP-OAUTH.md`) works too, resolving to the
 * same principal and authorities by its scope. Elsewhere on this chain it's refused like an unknown
 * token: those tokens are bound to the MCP endpoint (RFC 8707), and a connected app has no business
 * with the REST API. [oauthTokens] is null while OAuth is off.
 *
 * An absent or unusable token leaves the context empty; the chain's entry point turns that into
 * a 401. We never distinguish unknown / revoked / expired to the caller.
 *
 * Deliberately **not** a `@Component`: Spring Boot auto-registers a `Filter` bean in the servlet
 * chain for every request, and this one must run only inside the external security chain.
 * [dev.itayp.tasker.config.SecurityConfiguration] constructs it there instead.
 */
class ApiTokenAuthenticationFilter(
    private val apiTokenService: ApiTokenService,
    private val oauthTokens: OAuthAccessTokenResolver? = null,
) : OncePerRequestFilter() {

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        var authenticated = false
        val raw = bearerToken(request)
        if (raw != null) {
            val resolved = apiTokenService.resolve(raw)?.let { Triple(it.userId, it.scope, false) }
                ?: oauthTokens?.takeIf { isMcp(request) }?.resolve(raw)?.let { Triple(it.userId, it.scope, true) }
            if (resolved != null) {
                val (userId, scope, connectedApp) = resolved
                val authorities = buildList {
                    add(SimpleGrantedAuthority("ROLE_USER"))
                    if (connectedApp) add(SimpleGrantedAuthority(CONNECTED_APP))
                    add(SimpleGrantedAuthority(EXTERNAL_READ))
                    if (scope == ApiTokenScope.WRITE || scope == ApiTokenScope.PLAN) {
                        add(SimpleGrantedAuthority(EXTERNAL_WRITE))
                    }
                    if (scope == ApiTokenScope.PLAN) add(SimpleGrantedAuthority(EXTERNAL_PLAN))
                }
                val authentication = UsernamePasswordAuthenticationToken(
                    TaskerPrincipal(userId), null, authorities,
                )
                val context = SecurityContextHolder.getContextHolderStrategy().createEmptyContext()
                context.authentication = authentication
                SecurityContextHolder.getContextHolderStrategy().context = context
                authenticated = true
            }
        }

        try {
            filterChain.doFilter(request, response)
        } finally {
            // Clear only what we set. Nothing persists the context on a stateless chain, so a
            // token-authenticated principal would otherwise ride a pooled request thread; a
            // context set by anything else upstream is that filter's to unwind.
            if (authenticated) SecurityContextHolder.getContextHolderStrategy().clearContext()
        }
    }

    private fun isMcp(request: HttpServletRequest): Boolean =
        request.requestURI.removePrefix(request.contextPath) == MCP_PATH

    private fun bearerToken(request: HttpServletRequest): String? {
        val header = request.getHeader(HttpHeaders.AUTHORIZATION) ?: return null
        if (!header.startsWith(BEARER_PREFIX, ignoreCase = true)) return null
        return header.substring(BEARER_PREFIX.length).trim().takeIf { it.isNotEmpty() }
    }

    companion object {
        private const val BEARER_PREFIX = "Bearer "
        private const val MCP_PATH = "/mcp"

        const val EXTERNAL_READ = "EXTERNAL_READ"
        const val EXTERNAL_WRITE = "EXTERNAL_WRITE"
        const val EXTERNAL_PLAN = "EXTERNAL_PLAN"

        /**
         * Marks an OAuth access token (a connected app) rather than an API token. Grants nothing;
         * it tells the MCP server which fix to suggest when a tool needs a wider scope.
         */
        const val CONNECTED_APP = "MCP_CONNECTED_APP"
    }
}
