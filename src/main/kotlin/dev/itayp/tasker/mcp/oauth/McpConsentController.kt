package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.ai.access.AiAccessService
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
 * where the access goes, the widest scope it asked for, and whether this account may connect.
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
    private val aiAccess: AiAccessService,
) {

    data class ConsentDetails(
        val clientName: String?,
        /** See [ClientDisplay.host]. */
        val clientHost: String?,
        /** See [ClientDisplay.documentHost]. */
        val documentHost: String?,
        /** See [ClientDisplay.localApp]. */
        val localApp: Boolean,
        val requestedScope: String,
        val claimed: Boolean,
        /** The account's setting for connected assistants; with it off the app couldn't do anything, so it can't connect. */
        val aiEnabled: Boolean,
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
                documentHost = display.documentHost,
                localApp = display.localApp,
                requestedScope = NestedScopeRequestConverter.widest(request.scopes) ?: NestedScopeRequestConverter.LEVELS.first(),
                claimed = users.findById(principal.userId).orElse(null)?.claimed == true,
                aiEnabled = aiAccess.isExternalAiEnabledForUser(principal.userId),
            ),
        )
    }

    companion object {
        private val STATE = OAuth2TokenType(OAuth2ParameterNames.STATE)
    }
}
