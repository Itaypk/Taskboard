package dev.itayp.tasker.limits

import dev.itayp.tasker.config.UsageLimitProperties
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.repository.BacklogTaskCategoryRepository
import dev.itayp.tasker.repository.BacklogTaskRepository
import dev.itayp.tasker.repository.BacklogTaskTagRepository
import dev.itayp.tasker.repository.BoardMembershipRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * The one count check every creating path calls before it writes (GitHub issue #431). Each
 * `requireRoomFor…` throws [UsageLimitException] when adding [count] more would pass a limit in
 * [UsageLimitProperties].
 *
 * Only open (to-do) tasks count toward the open-task limits, so a long history never locks anyone out;
 * history has its own, much higher per-board ceiling. Reopening or unarchiving a task isn't checked
 * (the total ceiling bounds it), and recurrence roll-forward never is: completing a task must not fail.
 *
 * Count-then-insert isn't atomic, so concurrent creates can overshoot by a few. That's accepted: the
 * limits stop runaway growth, they aren't exact quotas.
 */
@Service
class UsageLimitService(
    private val limits: UsageLimitProperties,
    private val taskRepository: BacklogTaskRepository,
    private val membershipRepository: BoardMembershipRepository,
    private val categoryRepository: BacklogTaskCategoryRepository,
    private val tagRepository: BacklogTaskTagRepository,
) {

    /**
     * Room for [count] new open tasks on [boardId], created by [userId]. Checks the board's open and
     * total ceilings and the user's account-wide open limit.
     */
    fun requireRoomForTasks(userId: UUID, boardId: UUID, count: Int = 1) {
        if (count <= 0) return
        requireRoomOnBoard(boardId, open = count, total = count)
        requireRoomOnAccount(userId, open = count)
    }

    /** The account-wide open-task limit alone, for tasks landing on a board that doesn't exist yet. */
    fun requireRoomOnAccount(userId: UUID, open: Int) {
        if (open <= 0) return
        check(UsageLimit.OPEN_TASKS_PER_ACCOUNT, taskRepository.countOnMemberBoards(userId, TaskStatus.TODO), open)
    }

    /**
     * Board-level ceilings only, for tasks that change board without being new to the user (a move
     * between two of their boards leaves the account-wide count as it was).
     */
    fun requireRoomOnBoard(boardId: UUID, open: Int, total: Int) {
        if (open > 0) {
            check(UsageLimit.OPEN_TASKS_PER_BOARD, taskRepository.countByBoardIdAndStatus(boardId, TaskStatus.TODO), open)
        }
        if (total > 0) check(UsageLimit.TOTAL_TASKS_PER_BOARD, taskRepository.countByBoardId(boardId), total)
    }

    /** Room for [count] more board memberships for [userId] (a new, copied or joined board). */
    fun requireRoomForBoards(userId: UUID, count: Int = 1) {
        if (count <= 0) return
        check(UsageLimit.BOARDS_PER_ACCOUNT, membershipRepository.countByUserId(userId), count)
    }

    fun requireRoomForCategories(boardId: UUID, count: Int = 1) {
        if (count <= 0) return
        check(UsageLimit.CATEGORIES_PER_BOARD, categoryRepository.countByBoardId(boardId), count)
    }

    fun requireRoomForTags(boardId: UUID, count: Int = 1) {
        if (count <= 0) return
        check(UsageLimit.TAGS_PER_BOARD, tagRepository.countByBoardId(boardId), count)
    }

    /**
     * For content that arrives whole (an account restore): refuses a batch that's over a limit on its
     * own, before anything is written. Counts already stored aren't involved.
     */
    fun requireWithin(limit: UsageLimit, count: Int) = check(limit, 0, count)

    fun max(limit: UsageLimit): Int = when (limit) {
        UsageLimit.OPEN_TASKS_PER_BOARD -> limits.openTasksPerBoard
        UsageLimit.OPEN_TASKS_PER_ACCOUNT -> limits.openTasksPerAccount
        UsageLimit.TOTAL_TASKS_PER_BOARD -> limits.totalTasksPerBoard
        UsageLimit.BOARDS_PER_ACCOUNT -> limits.boardsPerAccount
        UsageLimit.CATEGORIES_PER_BOARD -> limits.categoriesPerBoard
        UsageLimit.TAGS_PER_BOARD -> limits.tagsPerBoard
    }

    private fun check(limit: UsageLimit, current: Long, adding: Int) {
        val max = max(limit)
        if (current + adding > max) {
            logger.info("Usage limit {} reached ({} + {} > {})", limit, current, adding, max)
            throw UsageLimitException(limit, max)
        }
    }

    companion object {
        private val logger = LoggerFactory.getLogger(UsageLimitService::class.java)
    }
}

/** What a limit counts, and the stable error code clients key off. */
enum class UsageLimit(val code: String, val description: String) {
    OPEN_TASKS_PER_BOARD("TASK_LIMIT_REACHED", "open tasks on one board"),
    OPEN_TASKS_PER_ACCOUNT("TASK_LIMIT_REACHED", "open tasks across all of the user's boards"),
    TOTAL_TASKS_PER_BOARD("TASK_LIMIT_REACHED", "tasks on one board, done and archived included"),
    BOARDS_PER_ACCOUNT("BOARD_LIMIT_REACHED", "boards per account"),
    CATEGORIES_PER_BOARD("CATEGORY_LIMIT_REACHED", "categories on one board"),
    TAGS_PER_BOARD("TAG_LIMIT_REACHED", "tags on one board"),
}

/** A create would pass a [UsageLimit]. Maps to 409 with the limit's `code` (`ApiExceptionHandler`). */
class UsageLimitException(val limit: UsageLimit, val max: Int) :
    RuntimeException("Limit reached: at most $max ${limit.description}")
