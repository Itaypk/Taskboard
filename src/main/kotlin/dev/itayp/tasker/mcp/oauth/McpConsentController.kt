package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.repository.OAuthClientRepository
import dev.itayp.tasker.repository.UserRepository
import dev.itayp.tasker.security.TaskerPrincipal
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * What the consent page shows (`GET /api/oauth/consent?state=…`, session chain): the client's name,
 * the host to judge it by, the widest scope it asked for, and whether this account may connect.
 *
 * The `state` is the consent step's secret: it finds a pending authorization only for the user it
 * was started by, so anyone else, or an expired or finished flow, gets a 404.
 */
@RestController
@ConditionalOnBooleanProperty("tasker.mcp.oauth.enabled")
class McpConsentController(
    private val authorizations: OAuth2AuthorizationService,
    private val clients: OAuthClientRepository,
    private val users: UserRepository,
) {

    data class ConsentDetails(
        val clientName: String?,
        /** The host a user should trust: the metadata document's, else the redirect URI's. */
        val clientHost: String?,
        /** True when the redirect goes to this computer (a loopback address), so there's no host to show. */
        val localApp: Boolean,
        val requestedScope: String,
        val claimed: Boolean,
    )

    @GetMapping("/api/oauth/consent")
    fun details(@AuthenticationPrincipal principal: TaskerPrincipal, @RequestParam state: String): ResponseEntity<ConsentDetails> {
        val authorization = authorizations.findByToken(state, STATE)
            ?.takeIf { it.principalName == principal.userId.toString() }
            ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).build()
        val request = authorization.getAttribute<OAuth2AuthorizationRequest>(OAuth2AuthorizationRequest::class.java.name)
            ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).build()
        val client = clients.findById(UUID.fromString(authorization.registeredClientId)).orElse(null)
            ?: return ResponseEntity.status(HttpStatus.NOT_FOUND).build()

        val display = ClientDisplay.of(client, request.redirectUri)
        return ResponseEntity.ok(
            ConsentDetails(
                clientName = client.clientName,
                clientHost = display.host,
                localApp = display.localApp,
                requestedScope = NestedScopeRequestConverter.widest(request.scopes) ?: NestedScopeRequestConverter.LEVELS.first(),
                claimed = users.findById(principal.userId).orElse(null)?.claimed == true,
            ),
        )
    }

    companion object {
        private val STATE = OAuth2TokenType(OAuth2ParameterNames.STATE)
    }
}
