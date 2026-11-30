package dev.itayp.tasker.limits

import dev.itayp.tasker.config.UsageLimitProperties
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.repository.BacklogTaskCategoryRepository
import dev.itayp.tasker.repository.BacklogTaskRepository
import dev.itayp.tasker.repository.BacklogTaskTagRepository
import dev.itayp.tasker.repository.BoardMembershipRepository
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class UsageLimitServiceTest {

    private val taskRepository: BacklogTaskRepository = mock()
    private val membershipRepository: BoardMembershipRepository = mock()
    private val categoryRepository: BacklogTaskCategoryRepository = mock()
    private val tagRepository: BacklogTaskTagRepository = mock()
    private val limits = UsageLimitProperties(
        openTasksPerBoard = 10, openTasksPerAccount = 15, totalTasksPerBoard = 20,
        boardsPerAccount = 3, categoriesPerBoard = 4, tagsPerBoard = 5,
    )
    private val service = UsageLimitService(limits, taskRepository, membershipRepository, categoryRepository, tagRepository)

    private val userId = UUID.randomUUID()
    private val boardId = UUID.randomUUID()

    private fun counts(openOnBoard: Long = 0, totalOnBoard: Long = 0, openOnAccount: Long = 0) {
        whenever(taskRepository.countByBoardIdAndStatus(boardId, TaskStatus.TODO)).thenReturn(openOnBoard)
        whenever(taskRepository.countByBoardId(boardId)).thenReturn(totalOnBoard)
        whenever(taskRepository.countOnMemberBoards(userId, TaskStatus.TODO)).thenReturn(openOnAccount)
    }

    private fun assertRefused(limit: UsageLimit, block: () -> Unit) {
        val e = assertFailsWith<UsageLimitException> { block() }
        assertEquals(limit, e.limit)
    }

    @Test
    fun `a task fits up to the board's open limit exactly`() {
        counts(openOnBoard = 9, totalOnBoard = 9, openOnAccount = 9)
        service.requireRoomForTasks(userId, boardId)

        assertRefused(UsageLimit.OPEN_TASKS_PER_BOARD) { service.requireRoomForTasks(userId, boardId, 2) }
    }

    @Test
    fun `done and archived tasks count only toward the board's total ceiling`() {
        counts(openOnBoard = 1, totalOnBoard = 20, openOnAccount = 1)

        assertRefused(UsageLimit.TOTAL_TASKS_PER_BOARD) { service.requireRoomForTasks(userId, boardId) }
    }

    @Test
    fun `open tasks on the user's other boards count toward the account limit`() {
        counts(openOnBoard = 0, totalOnBoard = 0, openOnAccount = 15)

        assertRefused(UsageLimit.OPEN_TASKS_PER_ACCOUNT) { service.requireRoomForTasks(userId, boardId) }
    }

    @Test
    fun `a move checks only the target board, and only its total for a closed task`() {
        counts(openOnBoard = 10, totalOnBoard = 10, openOnAccount = 15)

        service.requireRoomOnBoard(boardId, open = 0, total = 1)
        assertRefused(UsageLimit.OPEN_TASKS_PER_BOARD) { service.requireRoomOnBoard(boardId, open = 1, total = 1) }
    }

    @Test
    fun `boards, categories and tags have their own limits`() {
        whenever(membershipRepository.countByUserId(userId)).thenReturn(3)
        whenever(categoryRepository.countByBoardId(boardId)).thenReturn(4)
        whenever(tagRepository.countByBoardId(boardId)).thenReturn(4)

        assertRefused(UsageLimit.BOARDS_PER_ACCOUNT) { service.requireRoomForBoards(userId) }
        assertRefused(UsageLimit.CATEGORIES_PER_BOARD) { service.requireRoomForCategories(boardId) }
        service.requireRoomForTags(boardId, 1)
        assertRefused(UsageLimit.TAGS_PER_BOARD) { service.requireRoomForTags(boardId, 2) }
    }

    @Test
    fun `nothing to add is never refused`() {
        whenever(tagRepository.countByBoardId(boardId)).thenReturn(99)

        service.requireRoomForTags(boardId, 0)
    }

    @Test
    fun `requireWithin checks a batch on its own`() {
        service.requireWithin(UsageLimit.BOARDS_PER_ACCOUNT, 3)
        assertRefused(UsageLimit.BOARDS_PER_ACCOUNT) { service.requireWithin(UsageLimit.BOARDS_PER_ACCOUNT, 4) }
    }

    @Test
    fun `the error carries a stable code and the configured maximum`() {
        whenever(membershipRepository.countByUserId(userId)).thenReturn(3)

        val e = assertFailsWith<UsageLimitException> { service.requireRoomForBoards(userId) }

        assertEquals("BOARD_LIMIT_REACHED", e.limit.code)
        assertEquals(3, e.max)
    }
}
