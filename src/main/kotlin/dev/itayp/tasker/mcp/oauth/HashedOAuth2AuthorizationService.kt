package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.jpa.OAuthGrantEntity
import dev.itayp.tasker.jpa.OAuthTokenEntity
import dev.itayp.tasker.jpa.OAuthTokenKind
import dev.itayp.tasker.repository.OAuthGrantRepository
import dev.itayp.tasker.repository.OAuthTokenRepository
import dev.itayp.tasker.security.TaskerPrincipal
import dev.itayp.tasker.util.CapabilityTokens
import org.slf4j.LoggerFactory
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.OAuth2AccessToken
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2ErrorCodes
import org.springframework.security.oauth2.core.OAuth2RefreshToken
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper
import java.security.Principal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * The library's authorization store, over `oauth_grant` and `oauth_token`, keeping **hashes only**.
 * Its own JDBC store keeps every token in plaintext, so a database dump would hand out working
 * credentials; here a dump yields nothing usable, as for API tokens.
 *
 * The library hands this an [OAuth2Authorization] holding token values and asks for it back by
 * value. Without the values, a loaded authorization carries [PLACEHOLDER] + hash for each token,
 * except the one it was looked up by, whose value the caller just gave us. That's the one the
 * library compares or acts on; the others it only checks for expiry or invalidation, or carries
 * along into the next [save], which recognizes placeholders and never hashes them twice.
 *
 * Refresh tokens rotate, and the old one stays as a row with `rotated_at` set. Presenting it again
 * within [McpOAuthProperties.refreshReuseGrace] is a client that refreshed twice at once: it gets a
 * new pair, and the pair it got the first time keeps working. Outside that window it's a replay,
 * and the grant is revoked with every token under it (RFC 9700, section 4.14.2).
 *
 * A grant that is gone stays gone: only a new authorization creates one, and a code exchange or
 * refresh that was under way while the user disconnected the app is refused (see [save]).
 *
 * A grant revoked, lapsed or past its consent state's expiry is never returned.
 */
open class HashedOAuth2AuthorizationService(
    private val grants: OAuthGrantRepository,
    private val tokens: OAuthTokenRepository,
    private val clients: RegisteredClientRepository,
    private val jsonMapper: JsonMapper,
    private val properties: McpOAuthProperties,
    private val clock: Clock,
) : OAuth2AuthorizationService {

    @Transactional
    override fun save(authorization: OAuth2Authorization) {
        val now = clock.instant()
        val grantId = UUID.fromString(authorization.id)
        // Inserted first, so its tokens' foreign key has a row to point at when they're flushed.
        val grant = grants.findForUpdate(grantId) ?: createGrant(authorization, now)
        if (grant.requestJson == null) {
            authorization.getAttribute<OAuth2AuthorizationRequest>(OAuth2AuthorizationRequest::class.java.name)?.let {
                grant.requestJson = jsonMapper.writeValueAsString(StoredAuthorizationRequest.of(it))
                grant.resource = it.additionalParameters[RESOURCE] as? String
            }
        }
        grant.scope = authorization.authorizedScopes.sorted().joinToString(" ").ifEmpty { null }

        val existing = tokens.findAllByGrantId(grantId)
        syncState(grantId, authorization.getAttribute(OAuth2ParameterNames.STATE), existing, now)
        authorization.getToken(OAuth2AuthorizationCode::class.java)?.let { sync(grantId, OAuthTokenKind.CODE, it, now) }
        authorization.accessToken?.let { token ->
            if (sync(grantId, OAuthTokenKind.ACCESS, token, now)) grant.lastUsedAt = now
        }
        authorization.refreshToken?.let { token ->
            if (sync(grantId, OAuthTokenKind.REFRESH, token, now)) grant.expiresAt = token.token.expiresAt
            rotateOutPresentedRefresh(authorization, hashOf(token.token.tokenValue), existing, now)
            // Invalidating a refresh token (a replayed code, a replay caught mid-refresh, the
            // client revoking it) ends the connection.
            if (token.isInvalidated && grant.revokedAt == null) revoke(grant, now)
        }
    }

    @Transactional
    override fun remove(authorization: OAuth2Authorization) {
        val grantId = UUID.fromString(authorization.id)
        tokens.deleteAllForGrants(listOf(grantId))
        grants.deleteById(grantId)
    }

    @Transactional(readOnly = true)
    override fun findById(id: String): OAuth2Authorization? {
        val grantId = runCatching { UUID.fromString(id) }.getOrNull() ?: return null
        val grant = grants.findById(grantId).orElse(null) ?: return null
        if (!isLive(grant, clock.instant())) return null
        return load(grant, presented = null)
    }

    // Not read-only: a replayed refresh token revokes its grant.
    @Transactional
    override fun findByToken(token: String, tokenType: OAuth2TokenType?): OAuth2Authorization? {
        val now = clock.instant()
        val row = tokens.findByTokenHash(CapabilityTokens.hash(token)) ?: return null
        val kind = OAuthTokenKind.valueOf(requireNotNull(row.kind))
        val wanted = when (tokenType?.value) {
            null -> setOf(OAuthTokenKind.ACCESS, OAuthTokenKind.REFRESH) // token revocation
            OAuth2ParameterNames.STATE -> setOf(OAuthTokenKind.STATE)
            OAuth2ParameterNames.CODE -> setOf(OAuthTokenKind.CODE)
            OAuth2TokenType.ACCESS_TOKEN.value -> setOf(OAuthTokenKind.ACCESS)
            OAuth2TokenType.REFRESH_TOKEN.value -> setOf(OAuthTokenKind.REFRESH)
            else -> emptySet()
        }
        if (kind !in wanted) return null
        val grant = grants.findById(requireNotNull(row.grantId)).orElse(null) ?: return null
        if (!isLive(grant, now)) return null
        if (kind == OAuthTokenKind.STATE && (row.invalidatedAt != null || row.expiresAt!! < now)) return null

        val rotatedAt = row.rotatedAt
        if (kind == OAuthTokenKind.REFRESH && rotatedAt != null &&
            Duration.between(rotatedAt, now) > properties.refreshReuseGrace
        ) {
            // Locked like every other change to a grant; null if the user disconnected it meanwhile.
            grants.findForUpdate(requireNotNull(grant.id))?.let { revoke(it, now) }
            logger.warn("Rotated-out refresh token presented again; revoked OAuth grant {} (user {})", grant.id, grant.userId)
            return null
        }
        return load(grant, presented = row to token)
    }

    private fun createGrant(authorization: OAuth2Authorization, now: Instant): OAuthGrantEntity {
        if (authorization.wasStored()) {
            logger.info("OAuth grant {} ended while it was in use; issuing nothing", authorization.id)
            throw OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT)
        }
        return grants.save(
            OAuthGrantEntity().apply {
                id = UUID.fromString(authorization.id)
                clientRef = UUID.fromString(authorization.registeredClientId)
                userId = UUID.fromString(authorization.principalName)
                createdAt = now
            },
        )
    }

    /** Whether this came from [load], rather than being a new authorization saved for the first time. */
    private fun OAuth2Authorization.wasStored() = getAttribute<Instant>(GRANT_CREATED_AT) != null

    private fun isLive(grant: OAuthGrantEntity, now: Instant): Boolean =
        grant.revokedAt == null && (grant.expiresAt == null || grant.expiresAt!! > now)

    private fun load(grant: OAuthGrantEntity, presented: Pair<OAuthTokenEntity, String>?): OAuth2Authorization? {
        val client = clients.findById(requireNotNull(grant.clientRef).toString()) ?: return null
        val userId = requireNotNull(grant.userId)
        val rows = tokens.findAllByGrantId(requireNotNull(grant.id))
        // The user disconnected the app between the two reads, taking every token with it.
        if (presented != null && rows.none { it.id == presented.first.id }) return null
        fun valueOf(row: OAuthTokenEntity) =
            if (row.id == presented?.first?.id) presented!!.second else PLACEHOLDER + row.tokenHash
        // The token looked up by, or else the newest of its kind (for refresh tokens, the newest not rotated out).
        fun pick(kind: OAuthTokenKind) = presented?.first?.takeIf { it.kind == kind.name }
            ?: rows.filter { it.kind == kind.name && it.rotatedAt == null }.maxByOrNull { it.issuedAt!! }

        val builder = OAuth2Authorization.withRegisteredClient(client)
            .id(grant.id.toString())
            .principalName(userId.toString())
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .authorizedScopes(scopesOf(grant.scope))
            .attribute(Principal::class.java.name, principal(userId))
            .attribute(GRANT_CREATED_AT, requireNotNull(grant.createdAt))
        grant.requestJson?.let {
            builder.attribute(
                OAuth2AuthorizationRequest::class.java.name,
                jsonMapper.readValue(it, StoredAuthorizationRequest::class.java).toRequest(),
            )
        }

        rows.filter { it.kind == OAuthTokenKind.STATE.name && it.invalidatedAt == null }
            .maxByOrNull { it.issuedAt!! }
            ?.let { builder.attribute(OAuth2ParameterNames.STATE, valueOf(it)) }

        pick(OAuthTokenKind.CODE)?.let { row ->
            builder.token(OAuth2AuthorizationCode(valueOf(row), row.issuedAt!!, row.expiresAt!!)) { markInvalidated(it, row) }
        }

        // The library wants an access token next to a public client's refresh token. Expired ones
        // are cleaned up, so stand in an expired placeholder when none is left.
        val access = pick(OAuthTokenKind.ACCESS)
        val accessToken = if (access != null) {
            OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER, valueOf(access), access.issuedAt, access.expiresAt, scopesOf(access.scope),
            )
        } else if (rows.any { it.kind == OAuthTokenKind.REFRESH.name }) {
            val epoch = Instant.EPOCH
            OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, MISSING_ACCESS, epoch, epoch.plusSeconds(1))
        } else {
            null
        }
        accessToken?.let { token -> builder.token(token) { if (access != null) markInvalidated(it, access) } }

        pick(OAuthTokenKind.REFRESH)?.let { row ->
            builder.token(OAuth2RefreshToken(valueOf(row), row.issuedAt!!, row.expiresAt!!)) { markInvalidated(it, row) }
            builder.attribute(LOADED_REFRESH_HASH, requireNotNull(row.tokenHash))
        }
        return builder.build()
    }

    /** Stores a token not seen before; marks a known one invalidated if the library did. True if new. */
    private fun sync(grantId: UUID, kind: OAuthTokenKind, token: OAuth2Authorization.Token<*>, now: Instant): Boolean {
        val value = token.token.tokenValue
        val hash = hashOf(value)
        val row = tokens.findByTokenHash(hash)
        if (row != null) {
            check(row.grantId == grantId) { "OAuth token belongs to another grant" }
            if (token.isInvalidated && row.invalidatedAt == null) {
                row.invalidatedAt = now
                tokens.save(row)
            }
            return false
        }
        // A placeholder whose row is gone (an access token cleaned up after expiry): nothing to store.
        if (value.startsWith(PLACEHOLDER)) return false
        tokens.save(
            OAuthTokenEntity().apply {
                this.grantId = grantId
                this.kind = kind.name
                tokenHash = hash
                scope = (token.token as? OAuth2AccessToken)?.scopes?.sorted()?.joinToString(" ")
                issuedAt = token.token.issuedAt ?: now
                expiresAt = requireNotNull(token.token.expiresAt) { "$kind without an expiry" }
                invalidatedAt = if (token.isInvalidated) now else null
            },
        )
        return true
    }

    /** The consent state is an attribute, not a token; it's gone from the authorization once used. */
    private fun syncState(grantId: UUID, state: String?, existing: List<OAuthTokenEntity>, now: Instant) {
        val open = existing.filter { it.kind == OAuthTokenKind.STATE.name && it.invalidatedAt == null }
        if (state == null) {
            open.forEach { it.invalidatedAt = now; tokens.save(it) }
            return
        }
        val hash = hashOf(state)
        if (existing.none { it.tokenHash == hash } && !state.startsWith(PLACEHOLDER)) {
            tokens.save(
                OAuthTokenEntity().apply {
                        this.grantId = grantId
                    kind = OAuthTokenKind.STATE.name
                    tokenHash = hash
                    issuedAt = now
                    expiresAt = now.plus(STATE_LIFETIME)
                },
            )
        }
    }

    /**
     * A refresh replaces the refresh token the authorization was loaded with. Only that one is
     * rotated out, not every other live one: after a refresh inside the grace window, the pair the
     * first refresh handed out must keep working, since the client may have kept either.
     */
    private fun rotateOutPresentedRefresh(
        authorization: OAuth2Authorization, currentHash: String, existing: List<OAuthTokenEntity>, now: Instant,
    ) {
        val loadedHash = authorization.getAttribute<String>(LOADED_REFRESH_HASH) ?: return
        if (loadedHash == currentHash) return
        existing.firstOrNull { it.tokenHash == loadedHash && it.rotatedAt == null }?.let {
            it.rotatedAt = now
            tokens.save(it)
        }
    }

    private fun revoke(grant: OAuthGrantEntity, now: Instant) {
        grant.revokedAt = now
        tokens.invalidateAllForGrant(requireNotNull(grant.id), now)
        logger.info("Revoked OAuth grant {} (user {})", grant.id, grant.userId)
    }

    private fun markInvalidated(metadata: MutableMap<String, Any>, row: OAuthTokenEntity) {
        if (row.invalidatedAt != null) metadata[OAuth2Authorization.Token.INVALIDATED_METADATA_NAME] = true
    }

    private fun principal(userId: UUID) = UsernamePasswordAuthenticationToken.authenticated(
        TaskerPrincipal(userId), null, listOf(SimpleGrantedAuthority("ROLE_USER")),
    )

    private fun scopesOf(scope: String?): Set<String> =
        scope?.split(' ')?.filter(String::isNotEmpty)?.toSet().orEmpty()

    /** The subset of an authorization request the token endpoint reads back. */
    data class StoredAuthorizationRequest(
        val authorizationUri: String,
        val clientId: String,
        val redirectUri: String?,
        val scopes: List<String>,
        val state: String?,
        val additionalParameters: Map<String, String>,
    ) {
        fun toRequest(): OAuth2AuthorizationRequest = OAuth2AuthorizationRequest.authorizationCode()
            .authorizationUri(authorizationUri)
            .clientId(clientId)
            .redirectUri(redirectUri)
            .scopes(scopes.toSet())
            .state(state)
            .additionalParameters(additionalParameters)
            .build()

        companion object {
            fun of(request: OAuth2AuthorizationRequest) = StoredAuthorizationRequest(
                authorizationUri = request.authorizationUri,
                clientId = request.clientId,
                redirectUri = request.redirectUri,
                scopes = request.scopes.sorted(),
                state = request.state,
                // Single-valued parameters only (code_challenge, its method, resource); the request
                // validator refuses a repeated resource before anything is stored.
                additionalParameters = request.additionalParameters
                    .mapNotNull { (key, value) -> (value as? String)?.let { key to it } }
                    .toMap(),
            )
        }
    }

    companion object {
        private val logger = LoggerFactory.getLogger(HashedOAuth2AuthorizationService::class.java)

        /** Stands in for a token value we don't have; what follows is the stored hash. */
        const val PLACEHOLDER = "sha256:"
        private val MISSING_ACCESS = PLACEHOLDER + "0".repeat(64)

        /** Attribute: when the grant was created, which caps its refresh tokens' expiry. */
        const val GRANT_CREATED_AT = "dev.itayp.tasker.oauth.grantCreatedAt"

        /** Attribute: the refresh token the authorization was loaded with, to rotate out on save. */
        private const val LOADED_REFRESH_HASH = "dev.itayp.tasker.oauth.loadedRefreshHash"

        const val RESOURCE = "resource"

        /** The library doesn't expire a consent state; we do. */
        private val STATE_LIFETIME: Duration = Duration.ofMinutes(30)

        private fun hashOf(value: String): String =
            if (value.startsWith(PLACEHOLDER)) value.removePrefix(PLACEHOLDER) else CapabilityTokens.hash(value)
    }
}
