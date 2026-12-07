package dev.itayp.tasker

import dev.itayp.tasker.model.request.CreateBacklogTaskRequest
import dev.itayp.tasker.model.request.TagInput
import dev.itayp.tasker.model.request.UpdateBacklogTaskRequest
import dev.itayp.tasker.repository.BacklogTaskCategoryRepository
import dev.itayp.tasker.repository.BacklogTaskRepository
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.BoardMembershipService
import dev.itayp.tasker.service.EmailLoginOutcome
import dev.itayp.tasker.service.TaskEditConflictException
import dev.itayp.tasker.service.UserAuthService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.ContextConfiguration
import java.util.UUID

/**
 * Optimistic concurrency on tasks (#450) against real Postgres: the `version` column from changeset
 * 027, Hibernate's `@Version` bump, and the service's check of the version a caller edited from.
 */
@SpringBootTest
@ActiveProfiles("prod")
@ContextConfiguration(initializers = [AbstractIntegrationTest.Initializer::class])
class TaskEditConflictIntegrationTest(
    @Autowired val userAuthService: UserAuthService,
    @Autowired val membershipService: BoardMembershipService,
    @Autowired val backlogTaskService: BacklogTaskService,
    @Autowired val categoryRepository: BacklogTaskCategoryRepository,
    @Autowired val taskRepository: BacklogTaskRepository,
) {

    private val userId: UUID by lazy {
        (userAuthService.loginByEmail("conflicts-${UUID.randomUUID()}@example.com") as EmailLoginOutcome.Success).user.id!!
    }
    private val boardId: UUID by lazy { membershipService.listBoardIds(userId).first() }
    private val categoryId: String by lazy { categoryRepository.findAllByBoardId(boardId).first().id!!.toString() }

    private fun edit(taskId: UUID, title: String, version: Long?, tags: List<TagInput> = emptyList()) =
        backlogTaskService.updateTask(
            userId, boardId, taskId,
            UpdateBacklogTaskRequest(title = title, categoryId = categoryId, tags = tags, version = version),
        )

    @Test
    fun `an edit from the current version saves and moves the version on`() {
        val created = backlogTaskService.createTask(userId, boardId, CreateBacklogTaskRequest(title = "Draft", categoryId = categoryId))
        assertThat(created.version).isEqualTo(0)

        val saved = edit(created.id, "First", created.version)

        assertThat(saved.version).isGreaterThan(created.version)
        assertThat(backlogTaskService.getTaskById(userId, boardId, created.id)!!.version).isEqualTo(saved.version)
    }

    @Test
    fun `a second edit from the same old copy is refused and changes nothing`() {
        val created = backlogTaskService.createTask(userId, boardId, CreateBacklogTaskRequest(title = "Draft", categoryId = categoryId))
        edit(created.id, "Theirs", created.version)

        assertThrows<TaskEditConflictException> { edit(created.id, "Mine", created.version) }

        assertThat(backlogTaskService.getTaskById(userId, boardId, created.id)!!.title).isEqualTo("Theirs")
    }

    @Test
    fun `an edit without a version is not checked`() {
        val created = backlogTaskService.createTask(userId, boardId, CreateBacklogTaskRequest(title = "Draft", categoryId = categoryId))
        edit(created.id, "Theirs", created.version)

        assertThat(edit(created.id, "Server side", null).title).isEqualTo("Server side")
    }

    @Test
    fun `changing only the tags still moves the version on`() {
        val created = backlogTaskService.createTask(userId, boardId, CreateBacklogTaskRequest(title = "Draft", categoryId = categoryId))

        val saved = edit(created.id, "Draft", created.version, tags = listOf(TagInput(label = "errands", colorId = "sage")))

        assertThat(saved.version).isGreaterThan(created.version)
    }

    @Test
    fun `a write from an entity read before someone else's save fails at flush`() {
        val created = backlogTaskService.createTask(userId, boardId, CreateBacklogTaskRequest(title = "Draft", categoryId = categoryId))
        val stale = taskRepository.findById(created.id).orElseThrow()
        edit(created.id, "Theirs", created.version)

        stale.estimatedMinutes = 15
        assertThrows<ObjectOptimisticLockingFailureException> { taskRepository.saveAndFlush(stale) }
    }
}
