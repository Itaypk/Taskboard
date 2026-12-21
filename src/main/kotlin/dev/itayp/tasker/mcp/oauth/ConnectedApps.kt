package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.jpa.OAuthClientEntity
import dev.itayp.tasker.jpa.OAuthClientKind
import dev.itayp.tasker.repository.OAuthClientRepository
import dev.itayp.tasker.repository.OAuthGrantRepository
import dev.itayp.tasker.repository.OAuthTokenRepository
import dev.itayp.tasker.security.TaskerPrincipal
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** How a client is named to its user, on the consent page and in Settings. */
data class ClientDisplay(
    /** The host a user should trust: the metadata document's, else the redirect URI's. */
    val host: String?,
    /** True when the redirect goes to this computer (a loopback address), so there's no host to show. */
    val localApp: Boolean,
) {
    companion object {
        private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "[::1]")

        fun of(client: OAuthClientEntity, redirectUri: String?): ClientDisplay {
            val redirect = redirectUri?.let { runCatching { URI(it) }.getOrNull() }
            val localApp = redirect?.scheme == "http" && redirect.host?.lowercase() in LOOPBACK_HOSTS
            val host = when {
                client.kind == OAuthClientKind.METADATA_DOCUMENT -> runCatching { URI(client.clientId!!).host }.getOrNull()
                localApp -> null
                else -> redirect?.host ?: redirect?.scheme
            }
            return ClientDisplay(host, localApp)
        }
    }
}

/** One connection in Settings → Connected apps. */
data class ConnectedApp(
    val id: UUID,
    val clientName: String?,
    val clientHost: String?,
    val localApp: Boolean,
    /** The widest scope granted: `read`, `write` or `plan`. */
    val scope: String,
    val connectedAt: Instant,
    /** When it last got an access token, so accurate to the token lifetime (an hour). */
    val lastUsedAt: Instant?,
    /** Set once the connection no longer works: revoked after a refresh-token replay, or lapsed unused. */
    val endedAt: Instant?,
)

/**
 * The user's side of OAuth connections (#379): list them and disconnect one.
 *
 * A connection is a grant that got as far as its first token; flows abandoned at consent aren't
 * one. Ended connections stay listed until the cleanup job deletes them a week later, so a client
 * that stopped working explains itself. Disconnecting deletes the grant with every token under it
 * rather than marking it revoked: there's nothing left to explain to the user who did it, and a
 * token that no longer exists fails the same way a revoked one does.
 */
@Service
@ConditionalOnBooleanProperty("tasker.mcp.oauth.enabled")
class ConnectedAppsService(
    private val grants: OAuthGrantRepository,
    private val tokens: OAuthTokenRepository,
    private val clients: OAuthClientRepository,
    private val jsonMapper: JsonMapper,
    private val clock: Clock,
) {

    @Transactional(readOnly = true)
    fun list(userId: UUID): List<ConnectedApp> {
        val now = clock.instant()
        val connections = grants.findAllByUserIdAndExpiresAtIsNotNullOrderByCreatedAtDesc(userId)
        val clientsById = clients.findAllById(connections.mapNotNull { it.clientRef }.toSet()).associateBy { it.id }
        return connections.mapNotNull { grant ->
            val client = clientsById[grant.clientRef] ?: return@mapNotNull null
            val redirectUri = grant.requestJson?.let {
                runCatching { jsonMapper.readValue(it, HashedOAuth2AuthorizationService.StoredAuthorizationRequest::class.java) }
                    .getOrNull()?.redirectUri
            }
            val display = ClientDisplay.of(client, redirectUri)
            val expiresAt = requireNotNull(grant.expiresAt)
            ConnectedApp(
                id = requireNotNull(grant.id),
                clientName = client.clientName,
                clientHost = display.host,
                localApp = display.localApp,
                scope = NestedScopeRequestConverter.widest(grant.scope?.split(' ').orEmpty().toSet())
                    ?: NestedScopeRequestConverter.LEVELS.first(),
                connectedAt = requireNotNull(grant.createdAt),
                lastUsedAt = grant.lastUsedAt,
                endedAt = grant.revokedAt ?: expiresAt.takeIf { !it.isAfter(now) },
            )
        }
    }

    /** False when the user has no such connection (someone else's counts as none). */
    @Transactional
    fun disconnect(userId: UUID, grantId: UUID): Boolean {
        val grant = grants.findById(grantId).orElse(null)?.takeIf { it.userId == userId } ?: return false
        tokens.deleteAllForGrants(listOf(grantId))
        grants.delete(grant)
        logger.info("Disconnected OAuth grant {} (client {})", grantId, grant.clientRef)
        return true
    }

    companion object {
        private val logger = LoggerFactory.getLogger(ConnectedAppsService::class.java)
    }
}

/**
 * Settings → Connected apps. On the session chain, like API token management, so an OAuth or API
 * token can't list or end connections.
 */
@RestController
@RequestMapping("/api/v1/connected-apps")
@ConditionalOnBooleanProperty("tasker.mcp.oauth.enabled")
class ConnectedAppsController(private val connectedApps: ConnectedAppsService) {

    @GetMapping
    fun list(@AuthenticationPrincipal principal: TaskerPrincipal): List<ConnectedApp> =
        connectedApps.list(principal.userId)

    @DeleteMapping("/{id}")
    fun disconnect(@AuthenticationPrincipal principal: TaskerPrincipal, @PathVariable id: UUID): ResponseEntity<Void> =
        if (connectedApps.disconnect(principal.userId, id)) ResponseEntity.noContent().build()
        else ResponseEntity.notFound().build()
}
