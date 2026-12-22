package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.jpa.ApiTokenScope
import dev.itayp.tasker.jpa.OAuthClientEntity
import dev.itayp.tasker.jpa.OAuthClientKind
import dev.itayp.tasker.ratelimit.RateLimiter
import dev.itayp.tasker.repository.OAuthClientRepository
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Clients over `oauth_client`. Every client gets the same policy, whatever it registered with:
 * public (no secret, so PKCE), the code and refresh grants, consent on every authorization, and all
 * three scopes as *allowed*. What a grant actually carries is what the user consents to.
 *
 * Only the client's identity and redirect URIs are stored, which is all a public client has. The
 * policy lives here so it can change without touching stored rows.
 *
 * A `client_id` that is an `https` URL is a Client ID Metadata Document: the row is a cache of the
 * fetched document, fetched again once the document's `Cache-Control` (clamped to between
 * [MIN_DOCUMENT_CACHE] and [MAX_DOCUMENT_CACHE]) says so. A transient failure keeps the cached copy
 * in use; a document that is gone or no longer valid makes the client unknown, so its flows and
 * refreshes fail with `invalid_client`.
 *
 * A document client nobody has used here yet is fetched only by [introduce], which
 * [DocumentClientFilter] calls for a signed-in user, within limits. Looking one up is not enough:
 * the library does that for anyone, before it knows who is asking. [documentFetches] bounds how often one host is fetched, so
 * nobody can use authorization requests to make the server hammer a site; over it, a client whose
 * cached copy has run out is unknown until the limit allows a fetch.
 */
open class McpRegisteredClientRepository(
    private val clients: OAuthClientRepository,
    private val documents: ClientMetadataDocuments,
    private val documentFetches: RateLimiter,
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
        entity.kind = if (ClientMetadataDocuments.isDocumentUrl(registeredClient.clientId)) {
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

    // Not transactional: a metadata document is fetched here, and no transaction should wait on that.
    override fun findByClientId(clientId: String): RegisteredClient? =
        clients.findByClientId(clientId)?.let { cached ->
            if (ClientMetadataDocuments.isDocumentUrl(clientId)) resolveDocumentClient(clientId, cached) else toRegisteredClient(cached)
        }

    /** Whether this client registered, or its document was fetched, before. */
    open fun isKnown(clientId: String): Boolean = clients.findByClientId(clientId) != null

    /** Fetches and stores the document of a client not seen before. If it's unusable, the client stays unknown. */
    open fun introduce(clientId: String) {
        resolveDocumentClient(clientId, cached = null)
    }

    private fun resolveDocumentClient(clientId: String, cached: OAuthClientEntity?): RegisteredClient? {
        val now = clock.instant()
        if (cached != null && cached.metadataExpiresAt?.isAfter(now) == true) return toRegisteredClient(cached)
        val host = runCatching { URI(clientId).host }.getOrNull() ?: return null
        if (!documentFetches.tryConsume(host)) {
            // Not even a stale copy: it may be stale because its document went away.
            logger.info("Not fetching another client metadata document from {} yet (rate limit)", host)
            return null
        }
        val document = try {
            documents.fetch(clientId)
        } catch (e: ClientMetadataDocuments.Failure) {
            val keep = e.transient && cached != null
            logger.info(
                "Client metadata document from {} unusable ({}); {}",
                host, e.reason, if (keep) "keeping the cached copy" else "client refused",
            )
            return if (keep) toRegisteredClient(cached) else null
        }
        val cacheFor = (document.maxAge ?: MAX_DOCUMENT_CACHE).coerceIn(MIN_DOCUMENT_CACHE, MAX_DOCUMENT_CACHE)
        val entity = cached ?: OAuthClientEntity().apply {
            id = UUID.randomUUID()
            this.clientId = clientId
            kind = OAuthClientKind.METADATA_DOCUMENT
            createdAt = now
        }
        entity.clientName = document.clientName
        entity.redirectUris = document.redirectUris.joinToString("\n")
        entity.metadataFetchedAt = now
        entity.metadataExpiresAt = now.plus(cacheFor)
        val saved = try {
            clients.save(entity)
        } catch (_: DataIntegrityViolationException) {
            // Another request cached the same document first.
            clients.findByClientId(clientId) ?: return null
        }
        if (cached == null) logger.info("Cached a new client metadata document from {}", host)
        return toRegisteredClient(saved)
    }

    private fun toRegisteredClient(entity: OAuthClientEntity): RegisteredClient = withPolicy(
        id = requireNotNull(entity.id).toString(),
        clientId = requireNotNull(entity.clientId),
        issuedAt = requireNotNull(entity.createdAt),
        clientName = entity.clientName,
        redirectUris = requireNotNull(entity.redirectUris).lines().filter(String::isNotBlank),
    )

    /** A client with our policy: what every stored client becomes, and what a registration creates. */
    open fun withPolicy(id: String, clientId: String, issuedAt: Instant, clientName: String?, redirectUris: List<String>): RegisteredClient =
        RegisteredClient.withId(id)
            .clientId(clientId)
            .clientIdIssuedAt(issuedAt)
            .clientName(clientName ?: clientId)
            .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
            .redirectUris { it.addAll(redirectUris) }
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

    companion object {
        private val logger = LoggerFactory.getLogger(McpRegisteredClientRepository::class.java)
        private val CODE_LIFETIME: Duration = Duration.ofMinutes(5)

        /** A document that says not to cache is still kept this long, so a flow doesn't fetch it repeatedly. */
        val MIN_DOCUMENT_CACHE: Duration = Duration.ofMinutes(5)

        /** And one that says nothing, or to cache longer, is fetched again after this. */
        val MAX_DOCUMENT_CACHE: Duration = Duration.ofDays(1)
    }
}
