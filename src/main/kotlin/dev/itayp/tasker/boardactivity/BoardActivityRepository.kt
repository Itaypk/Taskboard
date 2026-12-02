package dev.itayp.tasker.boardactivity

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface BoardActivityRepository : JpaRepository<BoardActivityEntity, UUID> {

    fun findAllByBoardIdInAndOccurredAtGreaterThanEqualOrderByOccurredAtAsc(
        boardIds: Collection<UUID>,
        occurredAt: Instant,
    ): List<BoardActivityEntity>

    @Modifying
    @Query("DELETE FROM BoardActivityEntity a WHERE a.occurredAt < :cutoff")
    fun deleteOlderThan(@Param("cutoff") cutoff: Instant): Int
}
