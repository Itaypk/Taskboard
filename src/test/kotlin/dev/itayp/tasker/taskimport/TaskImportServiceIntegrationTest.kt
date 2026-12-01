package dev.itayp.tasker.taskimport

import dev.itayp.tasker.crypto.BoardCryptoService
import dev.itayp.tasker.model.RecurrenceKind
import dev.itayp.tasker.model.TaskPriority
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.model.request.CreateBacklogTaskRequest
import dev.itayp.tasker.repository.BacklogTaskCategoryRepository
import dev.itayp.tasker.repository.BacklogTaskRepository
import dev.itayp.tasker.repository.BacklogTaskTagRepository
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.BoardAccessDeniedException
import dev.itayp.tasker.service.BoardMembershipService
import dev.itayp.tasker.service.BoardService
import dev.itayp.tasker.service.EmailLoginOutcome
import dev.itayp.tasker.service.UserAuthService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.util.UUID

/** The import pipeline end to end against H2: parser → writer → rows, and the summary agreeing with them. */
@SpringBootTest
@ActiveProfiles("dev")
class TaskImportServiceIntegrationTest(
    @Autowired val importService: TaskImportService,
    @Autowired val userAuthService: UserAuthService,
    @Autowired val membershipService: BoardMembershipService,
    @Autowired val boardService: BoardService,
    @Autowired val taskService: BacklogTaskService,
    @Autowired val taskRepository: BacklogTaskRepository,
    @Autowired val categoryRepository: BacklogTaskCategoryRepository,
    @Autowired val tagRepository: BacklogTaskTagRepository,
    @Autowired val boardCrypto: BoardCryptoService,
    @Autowired val transactionTemplate: TransactionTemplate,
) {
    private val fixture = javaClass.getResourceAsStream("/taskimport/todoist-project.csv")!!.readAllBytes()

    private fun register(): UUID =
        (userAuthService.loginByEmail("import-${UUID.randomUUID()}@example.com") as EmailLoginOutcome.Success).user.id!!

    private fun request(boardId: UUID? = null, confirm: Boolean, includeDuplicates: Boolean = false, content: ByteArray = fixture) =
        TaskImportRequest(content, "Household.csv", "todoist-csv", boardId, null, includeDuplicates, confirm)

    @Test
    fun `cuts a long file name to the board-name limit instead of refusing it`() {
        val userId = register()
        // The emoji straddles the limit, so the cut must drop it whole rather than leave half a surrogate pair.
        val longName = "Q".repeat(BoardService.MAX_BOARD_NAME_LENGTH - 1) + "🗂 and more"

        val report = importService.import(
            userId, TaskImportRequest(fixture, "$longName.csv", "todoist-csv", null, null, false, confirm = true),
        )

        assertThat(report.boardName).isEqualTo("Q".repeat(BoardService.MAX_BOARD_NAME_LENGTH - 1))
        assertThat(boardService.listBoardsForUser(userId).single { it.id == report.boardId }.name).isEqualTo(report.boardName)
    }

    private fun titlesOn(boardId: UUID): List<String> =
        taskRepository.findAllByBoardIdOrderBySortKeyAsc(boardId).filterNot { it.tutorial }
            .map { boardCrypto.decrypt(boardId, it.title)!! }

    @Test
    fun `summary writes nothing, and the import creates a new board matching it`() {
        val userId = register()
        val boardsBefore = membershipService.listBoardIds(userId)

        val summary = importService.import(userId, request(confirm = false))

        assertThat(membershipService.listBoardIds(userId)).isEqualTo(boardsBefore)
        assertThat(summary.imported).isFalse()
        assertThat(summary.target).isEqualTo(TaskImportReport.TargetKind.NEW_BOARD)
        assertThat(summary.boardName).isEqualTo("Household")
        assertThat(summary.tasks).isEqualTo(5)
        assertThat(summary.tasksWithLeftovers).isEqualTo(4)
        assertThat(summary.newCategories).containsExactly("Imported", "Home")
        assertThat(summary.newTags).containsExactly("errands", "home", "garden")

        val report = importService.import(userId, request(confirm = true))

        val boardId = report.boardId!!
        assertThat(membershipService.listBoardIds(userId)).contains(boardId).hasSize(boardsBefore.size + 1)
        assertThat(report.copy(imported = false, boardId = null)).isEqualTo(summary)
        assertThat(titlesOn(boardId))
            .containsExactly("Renew passport", "Household chores", "Water plants", "Call the bank", "Book dentist")
        // Only the categories the import needs: no seeded defaults on an import board.
        assertThat(categoryRepository.findAllByBoardId(boardId).map { it.label }).containsExactlyInAnyOrder("Imported", "Home")
        assertThat(tagRepository.findAllByBoardId(boardId).map { it.label }).containsExactlyInAnyOrder("errands", "home", "garden")
    }

    @Test
    fun `writes fields, checklists, comments and leftovers into the tasks`() {
        val userId = register()
        val boardId = importService.import(userId, request(confirm = true)).boardId!!

        val tasks = transactionTemplate.execute {
            taskRepository.findAllByBoardIdOrderBySortKeyAsc(boardId).associateBy { boardCrypto.decrypt(boardId, it.title)!! }
                .mapValues { (_, t) -> Triple(t, boardCrypto.decrypt(boardId, t.description), t.tags.map { it.label }) }
        }!!

        val (passport, passportDescription, passportTags) = tasks.getValue("Renew passport")
        assertThat(passport.priority).isEqualTo(TaskPriority.HIGH)
        assertThat(passport.deadline).isEqualTo(LocalDate.of(2026, 12, 15))
        assertThat(passport.estimatedMinutes).isEqualTo(30)
        assertThat(passport.status).isEqualTo(TaskStatus.TODO)
        assertThat(passportTags).containsExactly("errands")
        assertThat(passportDescription).isEqualTo("Bring the old one\n\nComments:\n- Office opens at 9")

        val (_, choresDescription, _) = tasks.getValue("Household chores")
        assertThat(choresDescription).isEqualTo(
            """
            - [ ] Clean the kitchen
              - [ ] Wipe the oven
            - [ ] Take out the trash

            From Todoist, not imported as fields:
            - Sub-task: Clean the kitchen: every friday, Sam
            - Sub-task: Take out the trash: p3
            """.trimIndent(),
        )

        val (plants, _, _) = tasks.getValue("Water plants")
        assertThat(plants.recurrence?.kind).isEqualTo(RecurrenceKind.EVERY_N_DAYS)
        assertThat(plants.relevantFrom).isNotNull()
        assertThat(plants.deadline).isEqualTo(plants.relevantFrom)
    }

    @Test
    fun `skips duplicates on an existing board unless asked, and matches categories by label`() {
        val userId = register()
        val boardId = membershipService.resolveDefaultBoard(userId)
        val home = categoryRepository.findAllByBoardId(boardId).first { it.label == "Home" }
        taskService.createTask(
            userId, boardId,
            CreateBacklogTaskRequest(title = "  renew   PASSPORT ", deadline = "2026-12-15", categoryId = home.id.toString()),
        )

        val summary = importService.import(userId, request(boardId, confirm = false))

        assertThat(summary.target).isEqualTo(TaskImportReport.TargetKind.EXISTING_BOARD)
        assertThat(summary.boardId).isEqualTo(boardId)
        assertThat(summary.tasks).isEqualTo(4)
        assertThat(summary.duplicates).isEqualTo(1)
        assertThat(summary.duplicateTitles).containsExactly("Renew passport")
        // "Home" is one of the seeded default categories, and the only task without a section was the duplicate.
        assertThat(summary.newCategories).isEmpty()

        importService.import(userId, request(boardId, confirm = true))
        val afterFirst = titlesOn(boardId)
        assertThat(afterFirst.count { it.trim().replace(Regex("\\s+"), " ").equals("renew passport", ignoreCase = true) }).isEqualTo(1)
        assertThat(categoryRepository.findAllByBoardId(boardId).count { it.label == "Home" }).isEqualTo(1)

        // Importing the same file again skips everything; with the toggle it imports them anyway.
        assertThat(importService.import(userId, request(boardId, confirm = false)).tasks).isZero()
        assertThat(importService.import(userId, request(boardId, confirm = false, includeDuplicates = true)).tasks).isEqualTo(5)
        // New tasks sort after the existing ones, in file order.
        assertThat(afterFirst.takeLast(4)).containsExactly("Household chores", "Water plants", "Call the bank", "Book dentist")
    }

    @Test
    fun `refuses a board the user isn't a member of before reading the file`() {
        val owner = register()
        val stranger = register()
        val boardId = membershipService.resolveDefaultBoard(owner)

        assertThatThrownBy { importService.import(stranger, request(boardId, confirm = false, content = "garbage".toByteArray())) }
            .isInstanceOf(BoardAccessDeniedException::class.java)
    }

    @Test
    fun `rejects files over the task cap and files without tasks`() {
        val userId = register()
        val tooMany = buildString {
            append("TYPE,CONTENT\n")
            repeat(TaskImportService.MAX_TASKS + 1) { append("task,Task $it\n") }
        }.toByteArray()

        assertThatThrownBy { importService.import(userId, request(confirm = false, content = tooMany)) }
            .isInstanceOfSatisfying(TaskImportException::class.java) {
                assertThat(it.code).isEqualTo(TaskImportErrorCode.TOO_MANY_TASKS)
            }
        assertThatThrownBy { importService.import(userId, request(confirm = false, content = "TYPE,CONTENT\nsection,Empty\n".toByteArray())) }
            .isInstanceOfSatisfying(TaskImportException::class.java) {
                assertThat(it.code).isEqualTo(TaskImportErrorCode.NO_TASKS)
            }
    }
}
