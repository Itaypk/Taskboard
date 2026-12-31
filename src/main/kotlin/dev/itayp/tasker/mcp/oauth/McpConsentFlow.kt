package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.ai.access.AiAccessService
import dev.itayp.tasker.jpa.ApiTokenScope
import dev.itayp.tasker.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.security.core.AuthenticationException
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationConsentAuthenticationContext
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.authentication.AuthenticationConverter
import org.springframework.web.util.UriComponentsBuilder
import java.util.UUID
import java.util.function.Consumer

// The browser's part of an authorization (phase 4 of docs/MCP-OAUTH.md): signing in, then the
// SPA's consent page at /connect, which posts the user's choice back to /oauth2/authorize.

/** The SPA route for both steps: `?next=` to sign in first, the library's `?client_id&state&scope` to consent. */
const val CONNECT_PAGE = "/connect"

/**
 * Widens what an authorization asks for to every scope up to the widest it named, and asks for all
 * three when it named none.
 *
 * Our scopes nest (`read` ⊂ `write` ⊂ `plan`), but the library only lets consent grant scopes that
 * were requested, so a client asking for `plan` alone couldn't be narrowed to `write` at consent,
 * and one asking for nothing would get a token that can do nothing. Unknown scopes are kept, so the
 * validator still refuses them with `invalid_scope`.
 */
class NestedScopeRequestConverter(private val delegate: AuthenticationConverter) : AuthenticationConverter {

    override fun convert(request: HttpServletRequest) = when (val converted = delegate.convert(request)) {
        is OAuth2AuthorizationCodeRequestAuthenticationToken -> OAuth2AuthorizationCodeRequestAuthenticationToken(
            converted.authorizationUri,
            converted.clientId,
            converted.principal as org.springframework.security.core.Authentication,
            converted.redirectUri,
            converted.state,
            withImpliedScopes(converted.scopes),
            converted.additionalParameters,
        )
        else -> converted
    }

    companion object {
        /** Narrowest first. */
        val LEVELS = listOf(ApiTokenScope.READ, ApiTokenScope.WRITE, ApiTokenScope.PLAN)

        fun withImpliedScopes(scopes: Set<String>): Set<String> {
            val widest = scopes.maxOfOrNull(LEVELS::indexOf)?.takeIf { it >= 0 } ?: LEVELS.lastIndex
            return scopes + LEVELS.take(widest + 1)
        }

        /** The widest of our scopes in [scopes], or null when there's none. */
        fun widest(scopes: Collection<String>): String? = LEVELS.lastOrNull { it in scopes }
    }
}

/**
 * A browser that isn't signed in at the authorization endpoint goes to the SPA's sign-in, which
 * brings it back to the same authorization URL afterwards. Everything else gets a plain `401`:
 * the other endpoints authenticate clients, not people.
 */
class McpSignInEntryPoint(private val authorizationEndpoint: String) : AuthenticationEntryPoint {

    override fun commence(request: HttpServletRequest, response: HttpServletResponse, authException: AuthenticationException) {
        if (request.method != "GET" || request.requestURI != authorizationEndpoint) {
            response.sendError(HttpStatus.UNAUTHORIZED.value())
            return
        }
        val authorizationUrl = request.requestURI + (request.queryString?.let { "?$it" } ?: "")
        val signIn = UriComponentsBuilder.fromPath(CONNECT_PAGE).queryParam("next", "{next}")
            .encode().buildAndExpand(authorizationUrl).toUriString()
        response.sendRedirect(signIn)
    }
}

/**
 * Grants nothing to an account that can't connect an app, turning its consent into `access_denied`:
 * one that isn't claimed (decision 4: a demo account is reclaimed after a while, and its connection
 * would then stop working without explanation), or one with connected assistants turned off, where
 * no tool would run (`McpToolExecutor`). The consent page explains both; this is the server's side of it.
 */
class ConnectableAccountsOnly(
    private val users: UserRepository,
    private val aiAccess: AiAccessService,
) : Consumer<OAuth2AuthorizationConsentAuthenticationContext> {

    override fun accept(context: OAuth2AuthorizationConsentAuthenticationContext) {
        val userId = runCatching { UUID.fromString(context.authorization.principalName) }.getOrNull()
        val claimed = userId?.let { users.findById(it).orElse(null)?.claimed } == true
        if (!claimed || !aiAccess.isExternalAiEnabledForUser(userId)) context.authorizationConsent.authorities { it.clear() }
    }
}
