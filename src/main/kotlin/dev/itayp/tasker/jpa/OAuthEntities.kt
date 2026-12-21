package dev.itayp.tasker.jpa

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.UuidGenerator
import java.time.Instant
import java.util.UUID

// OAuth for MCP clients (#379, docs/MCP-OAUTH.md). The authorization server's state, mapped onto
// the library's model by `HashedOAuth2AuthorizationService` and `McpRegisteredClientRepository`.

/** A client that can ask for a grant: dynamically registered, or resolved from a metadata document. */
@Entity
@Table(name = "oauth_client")
class OAuthClientEntity {
    @Id
    var id: UUID? = null

    /** Generated for a dynamic registration; the document's URL for a metadata-document client. */
    @Column(name = "client_id", nullable = false, length = 512)
    var clientId: String? = null

    /** Self-asserted by the client, so never shown without the redirect URI's host next to it. */
    @Column(name = "client_name", length = 200)
    var clientName: String? = null

    /** One URI per line. */
    @Column(name = "redirect_uris", nullable = false, columnDefinition = "TEXT")
    var redirectUris: String? = null

    /** One of [OAuthClientKind]. */
    @Column(nullable = false, length = 16)
    var kind: String? = null

    @Column(name = "created_at", nullable = false)
    var createdAt: Instant? = null

    @Column(name = "last_used_at")
    var lastUsedAt: Instant? = null

    /** When the metadata document was last fetched; null for a dynamic registration. */
    @Column(name = "metadata_fetched_at")
    var metadataFetchedAt: Instant? = null

    /** When the cached metadata document must be fetched again; null for a dynamic registration. */
    @Column(name = "metadata_expires_at")
    var metadataExpiresAt: Instant? = null
}

object OAuthClientKind {
    /** Registered through RFC 7591 dynamic client registration. */
    const val DYNAMIC = "DYNAMIC"

    /** Its `client_id` is the URL of a Client ID Metadata Document. */
    const val METADATA_DOCUMENT = "CIMD"
}

/**
 * One authorization flow: pending while the user signs in and consents, then a connection that
 * lasts while its refresh tokens are used, until [expiresAt] or [revokedAt].
 */
@Entity
@Table(name = "oauth_grant")
class OAuthGrantEntity {
    @Id
    var id: UUID? = null

    /** The `oauth_client` row (its primary key, not the OAuth `client_id`). */
    @Column(name = "client_ref", nullable = false)
    var clientRef: UUID? = null

    @Column(name = "user_id", nullable = false)
    var userId: UUID? = null

    /** The scope the user consented to, space-separated. Null until consent. */
    @Column(length = 64)
    var scope: String? = null

    /** The RFC 8707 resource the grant is bound to. */
    @Column(length = 512)
    var resource: String? = null

    /** The authorization request, which the code exchange checks against (redirect URI, PKCE). */
    @Column(name = "request_json", columnDefinition = "TEXT")
    var requestJson: String? = null

    @Column(name = "created_at", nullable = false)
    var createdAt: Instant? = null

    /** When an access token was last issued under this grant. */
    @Column(name = "last_used_at")
    var lastUsedAt: Instant? = null

    /** The newest refresh token's expiry: the connection lapses then unless it's refreshed. */
    @Column(name = "expires_at")
    var expiresAt: Instant? = null

    @Column(name = "revoked_at")
    var revokedAt: Instant? = null
}

/** A secret issued under a grant, stored by hash only. */
@Entity
@Table(name = "oauth_token")
class OAuthTokenEntity {
    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    var id: UUID? = null

    @Column(name = "grant_id", nullable = false)
    var grantId: UUID? = null

    /** One of [OAuthTokenKind]'s names. */
    @Column(nullable = false, length = 16)
    var kind: String? = null

    /** SHA-256 hex of the secret (`CapabilityTokens.hash`). */
    @Column(name = "token_hash", nullable = false, length = 64)
    var tokenHash: String? = null

    /** Access and refresh tokens: the scope they carry, space-separated. */
    @Column(length = 64)
    var scope: String? = null

    @Column(name = "issued_at", nullable = false)
    var issuedAt: Instant? = null

    @Column(name = "expires_at", nullable = false)
    var expiresAt: Instant? = null

    /** Used up (a code, a consent state) or revoked. */
    @Column(name = "invalidated_at")
    var invalidatedAt: Instant? = null

    /** Refresh tokens: when a newer one replaced it. Presenting it after that is a replay. */
    @Column(name = "rotated_at")
    var rotatedAt: Instant? = null
}

enum class OAuthTokenKind { STATE, CODE, ACCESS, REFRESH }
