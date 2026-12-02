package dev.itayp.tasker.notification.digest

import org.springframework.data.jpa.repository.JpaRepository
import java.time.LocalDate
import java.util.UUID

interface DailyDigestRepository : JpaRepository<DailyDigestEntity, UUID> {
    fun existsByUserIdAndDigestDate(userId: UUID, digestDate: LocalDate): Boolean

    /** The user's most recent sent digest: where the next one's shared-board window starts. */
    fun findFirstByUserIdOrderBySentAtDesc(userId: UUID): DailyDigestEntity?

    fun findByUnsubscribeTokenHash(unsubscribeTokenHash: String): DailyDigestEntity?
}
