package dev.itayp.tasker.service

import dev.itayp.tasker.crypto.noopBoardCryptoService
import dev.itayp.tasker.model.BacklogTask
import dev.itayp.tasker.model.BacklogTaskCategory
import dev.itayp.tasker.model.CategoryColor
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.repository.BacklogTaskRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class TaskSearchServiceTest {

    @Mock private lateinit var backlogTaskService: BacklogTaskService
    @Mock private lateinit var backlogTaskRepository: BacklogTaskRepository
    @Mock private lateinit var boardMembershipService: BoardMembershipService

    private val service by lazy {
        TaskSearchService(backlogTaskService, backlogTaskRepository, boardMembershipService, noopBoardCryptoService())
    }
    private val userId = UUID.randomUUID()

    private fun task(
        title: String,
        description: String? = null,
        status: TaskStatus = TaskStatus.TODO,
        updatedAt: String = "2026-01-01T00:00:00Z",
    ): BacklogTask {
        val boardId = UUID.randomUUID()
        return BacklogTask(
            id = UUID.randomUUID(),
            boardId = boardId,
            assigneeUserId = null,
            title = title,
            description = description,
            url = null,
            priority = null,
            deadline = null,
            estimatedMinutes = null,
            status = status,
            category = BacklogTaskCategory(UUID.randomUUID(), boardId, "Work", CategoryColor.SUNSHINE),
            tags = emptySet(),
            sortKey = "a",
            createdAt = Instant.parse("2025-01-01T00:00:00Z"),
            updatedAt = Instant.parse(updatedAt),
            rescheduleCount = 0,
            lastScheduledInSessionId = null,
            relevantFrom = null,
        )
    }

    /** Every board, every status, and tasks hidden from the assistant or waiting for a later date. */
    private fun givenTasks(vararg tasks: BacklogTask) {
        whenever(
            backlogTaskService.listTasks(
                userId, null, TaskStatus.entries.toSet(), emptySet(), hideFutureDated = false, includeHidden = true,
            ),
        ).thenReturn(tasks.toList())
    }

    private fun titles(query: String) = service.search(userId, query).tasks.map { it.title }

    @Test
    fun `every word has to appear, in any order and case, in the title or the description`() {
        givenTasks(
            task("Renew passport"),
            task("Call the office", description = "About the PASSPORT I need to renew"),
            task("Passport photos"),
        )

        assertThat(titles("  passport  RENEW ")).containsExactly("Renew passport", "Call the office")
    }

    @Test
    fun `open tasks come first, then title matches, then the latest changed`() {
        givenTasks(
            task("Dentist archived", status = TaskStatus.ARCHIVED, updatedAt = "2026-06-01T00:00:00Z"),
            task("Dentist done", status = TaskStatus.DONE, updatedAt = "2026-05-01T00:00:00Z"),
            task("Errands", description = "dentist", updatedAt = "2026-04-01T00:00:00Z"),
            task("Dentist old", updatedAt = "2026-01-01T00:00:00Z"),
            task("Dentist new", updatedAt = "2026-02-01T00:00:00Z"),
        )

        assertThat(titles("dentist"))
            .containsExactly("Dentist new", "Dentist old", "Errands", "Dentist done", "Dentist archived")
    }

    @Test
    fun `a long result is cut and says so`() {
        givenTasks(*Array(51) { task("Task $it") })

        val result = service.search(userId, "task")

        assertThat(result.tasks).hasSize(50)
        assertThat(result.truncated).isTrue()
    }

    @Test
    fun `a blank query reads nothing`() {
        assertThat(service.search(userId, "  ").tasks).isEmpty()
        verifyNoInteractions(backlogTaskService)
    }
}
