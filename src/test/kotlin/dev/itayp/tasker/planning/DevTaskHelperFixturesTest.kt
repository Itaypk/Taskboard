package dev.itayp.tasker.planning

import dev.itayp.tasker.config.DEV_USER_ID
import dev.itayp.tasker.model.request.CreateBacklogTaskRequest
import dev.itayp.tasker.repository.BacklogTaskCategoryRepository
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.BoardMembershipService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/** The dev page's fixtures make the real [PlannerTaskSelector.findStuckTask] pick the seeded task. */
@SpringBootTest
@ActiveProfiles("dev")
class DevTaskHelperFixturesTest(
    @Autowired val fixtures: DevTaskHelperFixtures,
    @Autowired val jdbcTemplate: JdbcTemplate,
    @Autowired val backlogTaskService: BacklogTaskService,
    @Autowired val boardMembershipService: BoardMembershipService,
    @Autowired val categoryRepository: BacklogTaskCategoryRepository,
) {
    private lateinit var taskId: UUID

    @BeforeEach
    fun createTask() {
        val boardId = boardMembershipService.resolveDefaultBoard(DEV_USER_ID)
        val categoryId = categoryRepository.findAllByBoardId(boardId).first().id!!.toString()
        taskId = backlogTaskService.createTask(DEV_USER_ID, boardId, CreateBacklogTaskRequest(title = "Clean the gutters", categoryId = categoryId)).id
    }

    @AfterEach
    fun cleanUp() {
        backlogTaskService.deleteTask(DEV_USER_ID, boardMembershipService.resolveDefaultBoard(DEV_USER_ID), taskId)
        jdbcTemplate.update("UPDATE backlog_task SET reschedule_count = 0, decline_count = 0, helper_offered_at = NULL")
        jdbcTemplate.update(
            "UPDATE user_settings SET task_helper_enabled = TRUE, task_helper_last_offered_at = NULL WHERE user_id = ?",
            DEV_USER_ID,
        )
    }

    private fun eligibleTask() = fixtures.status(DEV_USER_ID).tasks.single { it.id == taskId }
        .also { assertThat(it.blockedBy).isNull() }

    @Test
    fun `a task made stuck is the one the helper would ask about`() {
        val task = eligibleTask()

        fixtures.makeStuck(DEV_USER_ID, task.id, StuckSignal.DECLINED, 50)

        val status = fixtures.status(DEV_USER_ID)
        assertThat(status.wouldPickTaskId).isEqualTo(task.id)
        assertThat(status.tasks.single { it.id == task.id }.declineCount).isEqualTo(50)
    }

    @Test
    fun `reset clears the monthly cap, the per-task cooldown and turns the helper on`() {
        val task = eligibleTask()
        fixtures.makeStuck(DEV_USER_ID, task.id, StuckSignal.SLIPPED, 50)
        val now = Timestamp.from(Instant.now())
        jdbcTemplate.update("UPDATE backlog_task SET helper_offered_at = ? WHERE id = ?", now, task.id)
        jdbcTemplate.update(
            "UPDATE user_settings SET task_helper_enabled = FALSE, task_helper_last_offered_at = ? WHERE user_id = ?",
            now, DEV_USER_ID,
        )

        val before = fixtures.status(DEV_USER_ID)
        assertThat(before.enabled).isFalse()
        assertThat(before.userCapUntil).isNotNull()
        assertThat(before.tasks.single { it.id == task.id }.blockedBy).contains("cooldown")
        assertThat(before.wouldPickTaskId).isNotEqualTo(task.id)

        fixtures.reset(DEV_USER_ID)

        val after = fixtures.status(DEV_USER_ID)
        assertThat(after.enabled).isTrue()
        assertThat(after.userCapUntil).isNull()
        assertThat(after.wouldPickTaskId).isEqualTo(task.id)
    }
}
