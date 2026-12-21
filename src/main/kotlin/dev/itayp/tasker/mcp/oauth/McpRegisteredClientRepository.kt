package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.jpa.ApiTokenScope
import dev.itayp.tasker.jpa.OAuthClientEntity
import dev.itayp.tasker.jpa.OAuthClientKind
import dev.itayp.tasker.repository.OAuthClientRepository
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Clients over `oauth_client`. Every client gets the same policy, whatever it registered with:
 * public (no secret, so PKCE), the code and refresh grants, consent on every authorization, and all
 * three scopes as *allowed*. What a grant actually carries is what the user consents to.
 *
 * Only the client's identity and redirect URIs are stored, which is all a public client has. The
 * policy lives here so it can change without touching stored rows.
 */
open class McpRegisteredClientRepository(
    private val clients: OAuthClientRepository,
    private val properties: McpOAuthProperties,
    private val clock: Clock,
) : RegisteredClientRepository {

    @Transactional
    override fun save(registeredClient: RegisteredClient) {
        val id = UUID.fromString(registeredClient.id)
        val entity = clients.findById(id).orElse(null) ?: OAuthClientEntity().apply {
            this.id = id
            createdAt = registeredClient.clientIdIssuedAt ?: clock.instant()
        }
        entity.clientId = registeredClient.clientId
        entity.clientName = registeredClient.clientName.takeIf { it != registeredClient.clientId }?.take(200)
        entity.redirectUris = registeredClient.redirectUris.joinToString("\n")
        entity.kind = if (registeredClient.clientId.startsWith("https://")) {
            OAuthClientKind.METADATA_DOCUMENT
        } else {
            OAuthClientKind.DYNAMIC
        }
        clients.save(entity)
    }

    @Transactional(readOnly = true)
    override fun findById(id: String): RegisteredClient? {
        val uuid = runCatching { UUID.fromString(id) }.getOrNull() ?: return null
        return clients.findById(uuid).orElse(null)?.let(::toRegisteredClient)
    }

    @Transactional(readOnly = true)
    override fun findByClientId(clientId: String): RegisteredClient? =
        clients.findByClientId(clientId)?.let(::toRegisteredClient)

    private fun toRegisteredClient(entity: OAuthClientEntity): RegisteredClient {
        val clientId = requireNotNull(entity.clientId)
        return RegisteredClient.withId(requireNotNull(entity.id).toString())
            .clientId(clientId)
            .clientIdIssuedAt(requireNotNull(entity.createdAt))
            .clientName(entity.clientName ?: clientId)
            .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
            .redirectUris { it.addAll(requireNotNull(entity.redirectUris).lines().filter(String::isNotBlank)) }
            .scopes { it.addAll(ApiTokenScope.allowedValues) }
            .clientSettings(
                ClientSettings.builder()
                    .requireProofKey(true)
                    // Every connection is shown to the user: client names are self-asserted, and
                    // the consent page is where the scope can be narrowed.
                    .requireAuthorizationConsent(true)
                    .build(),
            )
            .tokenSettings(
                TokenSettings.builder()
                    .accessTokenFormat(OAuth2TokenFormat.REFERENCE)
                    .accessTokenTimeToLive(properties.accessTokenLifetime)
                    .refreshTokenTimeToLive(properties.idleLifetime)
                    .reuseRefreshTokens(false)
                    .authorizationCodeTimeToLive(CODE_LIFETIME)
                    .build(),
            )
            .build()
    }

    companion object {
        private val CODE_LIFETIME: Duration = Duration.ofMinutes(5)
    }
}
