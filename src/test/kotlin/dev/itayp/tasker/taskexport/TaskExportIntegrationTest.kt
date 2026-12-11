package dev.itayp.tasker.taskexport

import dev.itayp.tasker.crypto.BoardCryptoService
import dev.itayp.tasker.model.request.CreateBacklogTaskRequest
import dev.itayp.tasker.model.request.RecurrenceInput
import dev.itayp.tasker.model.request.TagInput
import dev.itayp.tasker.repository.BacklogTaskCategoryRepository
import dev.itayp.tasker.repository.BacklogTaskRepository
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.BoardAccessDeniedException
import dev.itayp.tasker.service.BoardMembershipService
import dev.itayp.tasker.service.EmailLoginOutcome
import dev.itayp.tasker.service.UserAuthService
import dev.itayp.tasker.taskimport.TaskImportRequest
import dev.itayp.tasker.taskimport.TaskImportService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

/** Export end to end against H2, and the acceptance check of #432: export, import into a new board, same tasks. */
@SpringBootTest
@ActiveProfiles("dev")
class TaskExportIntegrationTest(
    @Autowired val exportService: TaskExportService,
    @Autowired val importService: TaskImportService,
    @Autowired val userAuthService: UserAuthService,
    @Autowired val membershipService: BoardMembershipService,
    @Autowired val taskService: BacklogTaskService,
    @Autowired val taskRepository: BacklogTaskRepository,
    @Autowired val categoryRepository: BacklogTaskCategoryRepository,
    @Autowired val boardCrypto: BoardCryptoService,
    @Autowired val transactionTemplate: TransactionTemplate,
) {
    private fun register(): UUID =
        (userAuthService.loginByEmail("export-${UUID.randomUUID()}@example.com") as EmailLoginOutcome.Success).user.id!!

    /** What a round trip should keep of a task. */
    private data class Snapshot(
        val title: String,
        val description: String?,
        val category: String?,
        val tags: Set<String>,
        val priority: String?,
        val deadline: String?,
        val estimate: Int?,
        val recurrence: String?,
    )

    private fun snapshot(boardId: UUID): List<Snapshot> = transactionTemplate.execute {
        taskRepository.findAllByBoardIdOrderBySortKeyAsc(boardId).filterNot { it.tutorial }.map { task ->
            Snapshot(
                title = boardCrypto.decrypt(boardId, task.title)!!,
                description = boardCrypto.decrypt(boardId, task.description),
                category = task.category?.label,
                tags = task.tags.mapNotNull { it.label }.toSet(),
                priority = task.priority?.name,
                // The import derives a recurring task's deadline from today, so the rule is what's compared.
                deadline = task.deadline?.takeIf { task.recurrence == null }?.toString(),
                estimate = task.estimatedMinutes,
                recurrence = task.recurrence?.toString(),
            )
        }
    }!!

    @Test
    fun `a board exported to Todoist CSV imports back into a new board with the same tasks`() {
        val userId = register()
        val boardId = membershipService.resolveDefaultBoard(userId)
        val categories = categoryRepository.findAllByBoardId(boardId).associateBy { it.label }
        val home = categories.getValue("Home").id.toString()
        val work = categories.getValue("Work").id.toString()
        fun create(request: CreateBacklogTaskRequest) = taskService.createTask(userId, boardId, request)

        create(
            CreateBacklogTaskRequest(
                title = "Renew passport", description = "Bring the old one\n- [ ] photo\n- [x] form", categoryId = home,
                priority = "high", deadline = "2026-12-15", estimatedMinutes = 30,
                tags = listOf(TagInput(label = "errands", colorId = "sage")),
            ),
        )
        create(
            CreateBacklogTaskRequest(
                title = "Water plants", categoryId = home, priority = "low",
                recurrence = RecurrenceInput(kind = "EVERY_N_DAYS", every = 3, dueWithinDays = 0),
            ),
        )
        create(
            CreateBacklogTaskRequest(
                title = "Send the report", categoryId = work, priority = "medium",
                recurrence = RecurrenceInput(kind = "WEEKLY", day = 4, dueWithinDays = 0),
            ),
        )
        create(CreateBacklogTaskRequest(title = "Old ticket", categoryId = work, status = "done"))

        val export = exportService.export(userId, boardId, "todoist-csv")
        assertThat(export.fileName).endsWith(".csv")
        assertThat(export.file.tasks).isEqualTo(3)
        assertThat(export.file.warnings.map { it.code }).containsExactly(ExportWarningCode.CLOSED_TASKS_LEFT_OUT)

        val report = importService.import(
            userId,
            TaskImportRequest(export.file.content, export.fileName, "todoist-csv", null, null, includeDuplicates = false, confirm = true),
        )

        // Tasks come back grouped by category, so order is compared within each category.
        val expected = snapshot(boardId).filter { it.title != "Old ticket" }.groupBy { it.category }
        assertThat(snapshot(report.boardId!!).groupBy { it.category }).isEqualTo(expected)
    }

    @Test
    fun `refuses a board the user isn't a member of`() {
        val owner = register()
        val stranger = register()
        val boardId = membershipService.resolveDefaultBoard(owner)

        assertThatThrownBy { exportService.export(stranger, boardId, "todoist-csv") }
            .isInstanceOf(BoardAccessDeniedException::class.java)
    }
}
