package dev.itayp.tasker.repository

import dev.itayp.tasker.jpa.BoardMembershipEntity
import dev.itayp.tasker.model.BoardRole
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.util.UUID

@Repository
interface BoardMembershipRepository : JpaRepository<BoardMembershipEntity, UUID> {

    fun findAllByUserId(userId: UUID): List<BoardMembershipEntity>

    fun findAllByBoardId(boardId: UUID): List<BoardMembershipEntity>

    fun findByUserIdAndBoardId(userId: UUID, boardId: UUID): BoardMembershipEntity?

    /** Owner count for a board — backs the "≥ 1 OWNER" invariant guards. */
    fun countByBoardIdAndRole(boardId: UUID, role: BoardRole): Long

    /** Total member count for a board — backs the "shared" badge in the switcher. */
    fun countByBoardId(boardId: UUID): Long

    /** Boards [userId] belongs to; backs the per-account board limit. */
    fun countByUserId(userId: UUID): Long

    /** Queues the "an owner turned AI on" notice for every member of [boardId] but [exceptUserId]. */
    @Modifying
    @Query("UPDATE BoardMembershipEntity m SET m.aiNotice = true WHERE m.boardId = :boardId AND m.userId <> :exceptUserId")
    fun raiseAiNotice(@Param("boardId") boardId: UUID, @Param("exceptUserId") exceptUserId: UUID): Int

    @Modifying
    @Query("UPDATE BoardMembershipEntity m SET m.aiNotice = false WHERE m.boardId = :boardId AND m.userId = :userId")
    fun dismissAiNotice(@Param("boardId") boardId: UUID, @Param("userId") userId: UUID): Int

    fun deleteAllByBoardId(boardId: UUID)
}
