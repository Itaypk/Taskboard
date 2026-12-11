package dev.itayp.tasker.service

import dev.itayp.tasker.model.request.CreateBacklogTaskRequest
import dev.itayp.tasker.model.request.RecurrenceInput
import dev.itayp.tasker.repository.BacklogTaskCategoryRepository
import dev.itayp.tasker.repository.BacklogTaskRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.util.UUID

/** The account export imported into a fresh account keeps recurring tasks recurring (#460). */
@SpringBootTest
@ActiveProfiles("dev")
class AccountExportRoundTripIntegrationTest(
    @Autowired val accountService: AccountService,
    @Autowired val accountImportService: AccountImportService,
    @Autowired val userAuthService: UserAuthService,
    @Autowired val membershipService: BoardMembershipService,
    @Autowired val taskService: BacklogTaskService,
    @Autowired val taskRepository: BacklogTaskRepository,
    @Autowired val categoryRepository: BacklogTaskCategoryRepository,
    @Autowired val transactionTemplate: TransactionTemplate,
) {
    private fun register(): UUID =
        (userAuthService.loginByEmail("roundtrip-${UUID.randomUUID()}@example.com") as EmailLoginOutcome.Success).user.id!!

    /** The schedule fields of each task, by sort key. */
    private fun schedules(boardId: UUID): List<List<Any?>> = transactionTemplate.execute {
        taskRepository.findAllByBoardIdOrderBySortKeyAsc(boardId).filterNot { it.tutorial }.map {
            listOf(it.sortKey, it.recurrence, it.relevantFrom, it.deadline, it.lastCompletedOn, it.status)
        }
    }!!

    @Test
    fun `recurrence rules, next occurrence and last completion survive export and import`() {
        val source = register()
        val boardId = membershipService.resolveDefaultBoard(source)
        val home = categoryRepository.findAllByBoardId(boardId).first { it.label == "Home" }.id.toString()
        val rent = taskService.createTask(
            source, boardId,
            CreateBacklogTaskRequest(
                title = "Pay rent", categoryId = home,
                recurrence = RecurrenceInput(kind = "MONTHLY", day = 31, dueWithinDays = 3),
            ),
        )
        taskService.createTask(
            source, boardId,
            CreateBacklogTaskRequest(
                title = "Water plants", categoryId = home,
                recurrence = RecurrenceInput(kind = "EVERY_N_DAYS", every = 3, dueWithinDays = 0),
            ),
        )
        taskService.createTask(source, boardId, CreateBacklogTaskRequest(title = "One-off", categoryId = home, deadline = "2026-12-24"))
        // A completion stamps lastCompletedOn on the original and saves a DONE copy.
        taskService.markDone(source, rent.id)
        val before = schedules(boardId)
        assertThat(before.mapNotNull { it[4] as LocalDate? }).isNotEmpty()

        val export = accountService.exportAccount(source)
        val target = register()
        accountImportService.import(target, export)

        assertThat(schedules(membershipService.resolveDefaultBoard(target))).isEqualTo(before)
    }
}
