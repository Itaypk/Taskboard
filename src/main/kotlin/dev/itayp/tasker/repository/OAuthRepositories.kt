package dev.itayp.tasker.repository

import dev.itayp.tasker.jpa.OAuthClientEntity
import dev.itayp.tasker.jpa.OAuthGrantEntity
import dev.itayp.tasker.jpa.OAuthTokenEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import jakarta.persistence.LockModeType
import java.time.Instant
import java.util.UUID

interface OAuthClientRepository : JpaRepository<OAuthClientEntity, UUID> {
    fun findByClientId(clientId: String): OAuthClientEntity?

    /**
     * Clients with no grant left, created before [createdBefore]: registered and never used, or
     * whose connections have all ended and been cleaned up. A metadata-document client is only a
     * cache, fetched again on its next use; a dynamic one registers again.
     */
    @Modifying
    @Query(
        "DELETE FROM OAuthClientEntity c WHERE c.createdAt < :createdBefore " +
            "AND NOT EXISTS (SELECT 1 FROM OAuthGrantEntity g WHERE g.clientRef = c.id)"
    )
    fun deleteUnused(@Param("createdBefore") createdBefore: Instant): Int
}

interface OAuthGrantRepository : JpaRepository<OAuthGrantEntity, UUID> {

    /** Locks the grant's row, so that ending a connection and issuing tokens for it take turns. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT g FROM OAuthGrantEntity g WHERE g.id = :id")
    fun findForUpdate(@Param("id") id: UUID): OAuthGrantEntity?

    /** A user's connections: grants that got as far as a token (a pending flow has no expiry yet). */
    fun findAllByUserIdAndExpiresAtIsNotNullOrderByCreatedAtDesc(userId: UUID): List<OAuthGrantEntity>

    /**
     * Grants nobody can use any more, kept a week past the end so a revoked connection still
     * explains itself in Settings for a while: revoked, lapsed, or abandoned before the first token.
     */
    @Query(
        "SELECT g.id FROM OAuthGrantEntity g WHERE g.revokedAt < :before OR g.expiresAt < :before " +
            "OR (g.expiresAt IS NULL AND g.createdAt < :pendingBefore)"
    )
    fun findEnded(@Param("before") before: Instant, @Param("pendingBefore") pendingBefore: Instant): List<UUID>
}

interface OAuthTokenRepository : JpaRepository<OAuthTokenEntity, UUID> {

    /** The hash is unique, so this is at most one row. */
    fun findByTokenHash(tokenHash: String): OAuthTokenEntity?

    fun findAllByGrantId(grantId: UUID): List<OAuthTokenEntity>

    @Modifying
    @Query(
        "UPDATE OAuthTokenEntity t SET t.invalidatedAt = :at " +
            "WHERE t.grantId = :grantId AND t.invalidatedAt IS NULL"
    )
    fun invalidateAllForGrant(@Param("grantId") grantId: UUID, @Param("at") at: Instant)

    @Modifying
    @Query("DELETE FROM OAuthTokenEntity t WHERE t.grantId IN :grantIds")
    fun deleteAllForGrants(@Param("grantIds") grantIds: Collection<UUID>)

    /**
     * Short-lived secrets past their use: consent states, codes and access tokens. Refresh tokens
     * stay as long as their grant, rotated-out ones included, since they're what detects a replay.
     */
    @Modifying
    @Query("DELETE FROM OAuthTokenEntity t WHERE t.kind <> 'REFRESH' AND t.expiresAt < :before")
    fun deleteExpiredShortLived(@Param("before") before: Instant): Int
}
