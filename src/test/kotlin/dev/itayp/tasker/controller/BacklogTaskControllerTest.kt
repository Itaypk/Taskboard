package dev.itayp.tasker.controller

import dev.itayp.tasker.config.SecurityConfiguration
import dev.itayp.tasker.limits.UsageLimit
import dev.itayp.tasker.limits.UsageLimitException
import dev.itayp.tasker.model.BacklogTask
import dev.itayp.tasker.model.BacklogTaskCategory
import dev.itayp.tasker.model.CategoryColor
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.security.TaskerPrincipal
import dev.itayp.tasker.service.AssigneeNotMemberException
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.BoardAccessDeniedException
import dev.itayp.tasker.jpa.BacklogTaskEntity
import dev.itayp.tasker.service.InvalidTaskUrlException
import dev.itayp.tasker.service.TaskEditConflictException
import dev.itayp.tasker.service.SameBoardMoveException
import dev.itayp.tasker.service.SortKeyGenerator
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.util.UUID

@WebMvcTest(BacklogTaskController::class)
@Import(SecurityConfiguration::class)
class BacklogTaskControllerTest(@Autowired val mockMvc: MockMvc) {

    @MockitoBean
    lateinit var backlogTaskService: BacklogTaskService

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000099")
    private val boardId = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val taskId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val categoryId = UUID.fromString("00000000-0000-0000-0000-000000000002")

    private val basePath = "/api/v1/boards/$boardId/tasks"

    private val auth = UsernamePasswordAuthenticationToken(
        TaskerPrincipal(userId),
        null,
        listOf(SimpleGrantedAuthority("ROLE_USER")),
    )

    private fun aTask(id: UUID = taskId, title: String = "Test Task") = BacklogTask(
        id = id,
        boardId = boardId,
        assigneeUserId = null,
        title = title,
        description = null,
        url = null,
        priority = null,
        deadline = null,
        estimatedMinutes = null,
        status = TaskStatus.TODO,
        category = BacklogTaskCategory(categoryId, boardId, "Work", CategoryColor.SUNSHINE),
        tags = emptySet(),
        sortKey = SortKeyGenerator.INITIAL,
        createdAt = Instant.parse("2026-01-01T00:00:00Z"),
        updatedAt = null,
        rescheduleCount = 0,
        lastScheduledInSessionId = null,
        relevantFrom = null,
    )

    @Test
    fun `GET tasks defaults to TODO filter`() {
        whenever(backlogTaskService.getTasks(userId, boardId, TaskStatus.TODO)).thenReturn(listOf(aTask()))

        mockMvc.perform(get(basePath).with(authentication(auth)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].title").value("Test Task"))
            .andExpect(jsonPath("$[0].status").value("todo"))
            .andExpect(jsonPath("$[0].categoryId").value(categoryId.toString()))
    }

    @Test
    fun `GET tasks with status=done filters to DONE`() {
        whenever(backlogTaskService.getTasks(userId, boardId, TaskStatus.DONE)).thenReturn(emptyList())

        mockMvc.perform(get("$basePath?status=done").with(authentication(auth)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$").isArray)
            .andExpect(jsonPath("$").isEmpty)
    }

    @Test
    fun `GET tasks with status=all passes null filter`() {
        whenever(backlogTaskService.getTasks(userId, boardId, null)).thenReturn(listOf(aTask()))

        mockMvc.perform(get("$basePath?status=all").with(authentication(auth)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].title").value("Test Task"))
    }

    @Test
    fun `GET tasks with invalid status returns 400`() {
        mockMvc.perform(get("$basePath?status=bogus").with(authentication(auth)))
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `GET tasks returns 200 with empty list`() {
        whenever(backlogTaskService.getTasks(userId, boardId, TaskStatus.TODO)).thenReturn(emptyList())

        mockMvc.perform(get(basePath).with(authentication(auth)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$").isArray)
            .andExpect(jsonPath("$").isEmpty)
    }

    @Test
    fun `GET tasks unauthenticated returns 401`() {
        mockMvc.perform(get(basePath))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `GET tasks on a board the user is not a member of returns 403`() {
        whenever(backlogTaskService.getTasks(userId, boardId, TaskStatus.TODO))
            .thenThrow(BoardAccessDeniedException(userId, boardId))

        mockMvc.perform(get(basePath).with(authentication(auth)))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `POST tasks returns 201 with created task`() {
        whenever(backlogTaskService.createTask(eq(userId), eq(boardId), any())).thenReturn(aTask(title = "New Task"))

        mockMvc.perform(
            post(basePath)
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"title":"New Task","status":"todo","categoryId":"$categoryId","tags":[]}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.title").value("New Task"))
            .andExpect(jsonPath("$.id").exists())
    }

    @Test
    fun `POST tasks over a usage limit returns 409 with a stable code and the limit`() {
        whenever(backlogTaskService.createTask(eq(userId), eq(boardId), any()))
            .thenThrow(UsageLimitException(UsageLimit.OPEN_TASKS_PER_BOARD, 5_000))

        mockMvc.perform(
            post(basePath)
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"title":"New Task","status":"todo","categoryId":"$categoryId","tags":[]}""")
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("TASK_LIMIT_REACHED"))
            .andExpect(jsonPath("$.limit").value(5_000))
            .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.startsWith("Limit reached: at most 5000 open tasks on one board")))
    }

    @Test
    fun `POST tasks with an invalid link returns a 400 problem detail with field errors`() {
        mockMvc.perform(
            post(basePath)
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"title":"New Task","status":"todo","categoryId":"$categoryId","url":"example.com","tags":[]}""")
        )
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.detail").value("Link must start with http:// or https://"))
            .andExpect(jsonPath("$.errors[0].field").value("url"))
            .andExpect(jsonPath("$.errors[0].message").value("Link must start with http:// or https://"))
    }

    @Test
    fun `PUT with a link the service rejects keeps the field-level error shape`() {
        // The update rule lives in the service (it needs the stored value), so the 400 comes from an
        // exception rather than bean validation — but the editor highlights `url` off the same list.
        whenever(backlogTaskService.updateTask(eq(userId), eq(boardId), eq(taskId), any()))
            .thenThrow(InvalidTaskUrlException())

        mockMvc.perform(
            put("$basePath/$taskId")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"title":"Task","status":"todo","categoryId":"$categoryId","url":"app:clear-tutorial","tags":[]}""")
        )
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.detail").value("Link must start with http:// or https://"))
            .andExpect(jsonPath("$.errors[0].field").value("url"))
    }

    @Test
    fun `PUT from a stale copy answers 409 with a code the SPA can key off`() {
        whenever(backlogTaskService.updateTask(eq(userId), eq(boardId), eq(taskId), any()))
            .thenThrow(TaskEditConflictException(taskId))

        mockMvc.perform(
            put("$basePath/$taskId")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"title":"Task","status":"todo","categoryId":"$categoryId","tags":[],"version":3}""")
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("TASK_EDIT_CONFLICT"))
    }

    @Test
    fun `PUT that loses a race to a concurrent write also answers 409`() {
        whenever(backlogTaskService.updateTask(eq(userId), eq(boardId), eq(taskId), any()))
            .thenThrow(ObjectOptimisticLockingFailureException(BacklogTaskEntity::class.java, taskId))

        mockMvc.perform(
            put("$basePath/$taskId")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"title":"Task","status":"todo","categoryId":"$categoryId","tags":[]}""")
        )
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.code").value("TASK_EDIT_CONFLICT"))
    }

    @Test
    fun `GET one task returns it with its version`() {
        whenever(backlogTaskService.getTaskById(userId, boardId, taskId)).thenReturn(aTask().copy(version = 5))

        mockMvc.perform(get("$basePath/$taskId").with(authentication(auth)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value(taskId.toString()))
            .andExpect(jsonPath("$.version").value(5))
    }

    @Test
    fun `GET one task that isn't on the board returns 404`() {
        whenever(backlogTaskService.getTaskById(userId, boardId, taskId)).thenReturn(null)

        mockMvc.perform(get("$basePath/$taskId").with(authentication(auth)))
            .andExpect(status().isNotFound)
    }

    @Test
    fun `POST duplicate returns 201 with the copy`() {
        whenever(backlogTaskService.duplicateTask(userId, boardId, taskId)).thenReturn(aTask(title = "Test Task (copy)"))

        mockMvc.perform(post("$basePath/$taskId/duplicate").with(authentication(auth)).with(csrf()))
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.title").value("Test Task (copy)"))
    }

    @Test
    fun `POST duplicate returns 404 when task not found`() {
        whenever(backlogTaskService.duplicateTask(userId, boardId, taskId))
            .thenThrow(NoSuchElementException("not found"))

        mockMvc.perform(post("$basePath/$taskId/duplicate").with(authentication(auth)).with(csrf()))
            .andExpect(status().isNotFound)
    }

    @Test
    fun `POST move returns 200 with the moved task`() {
        val targetBoardId = UUID.fromString("00000000-0000-0000-0000-0000000000c0")
        val targetCategoryId = UUID.fromString("00000000-0000-0000-0000-0000000000c1")
        whenever(backlogTaskService.moveTask(userId, boardId, taskId, targetBoardId, targetCategoryId)).thenReturn(aTask())

        mockMvc.perform(
            post("$basePath/$taskId/move")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"targetBoardId":"$targetBoardId","categoryId":"$targetCategoryId"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value(taskId.toString()))
    }

    @Test
    fun `POST move to the same board returns 400`() {
        whenever(backlogTaskService.moveTask(eq(userId), eq(boardId), eq(taskId), any(), any()))
            .thenThrow(SameBoardMoveException())

        mockMvc.perform(
            post("$basePath/$taskId/move")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"targetBoardId":"$boardId","categoryId":"$categoryId"}""")
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `PUT tasks-id returns 200 with updated task`() {
        whenever(backlogTaskService.updateTask(eq(userId), eq(boardId), eq(taskId), any()))
            .thenReturn(aTask(title = "Updated"))

        mockMvc.perform(
            put("$basePath/$taskId")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"title":"Updated","status":"todo","categoryId":"$categoryId","tags":[]}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.title").value("Updated"))
    }

    @Test
    fun `PUT tasks-id returns 404 when task not found`() {
        whenever(backlogTaskService.updateTask(any(), any(), any(), any()))
            .thenThrow(NoSuchElementException("not found"))

        mockMvc.perform(
            put("$basePath/$taskId")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"title":"X","status":"todo","categoryId":"$categoryId","tags":[]}""")
        )
            .andExpect(status().isNotFound)
    }

    @Test
    fun `PUT assignee returns 200 with the updated task`() {
        val assignee = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
        whenever(backlogTaskService.setAssignee(userId, boardId, taskId, assignee))
            .thenReturn(aTask().copy(assigneeUserId = assignee))

        mockMvc.perform(
            put("$basePath/$taskId/assignee")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"userId":"$assignee"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.assigneeUserId").value(assignee.toString()))
    }

    @Test
    fun `PUT assignee with null clears the assignee`() {
        whenever(backlogTaskService.setAssignee(userId, boardId, taskId, null)).thenReturn(aTask())

        mockMvc.perform(
            put("$basePath/$taskId/assignee")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"userId":null}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.assigneeUserId").doesNotExist())
    }

    @Test
    fun `PUT assignee with a malformed userId returns 400`() {
        mockMvc.perform(
            put("$basePath/$taskId/assignee")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"userId":"not-a-uuid"}""")
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `PUT assignee with a non-member target returns 400`() {
        val stranger = UUID.fromString("00000000-0000-0000-0000-0000000000bb")
        whenever(backlogTaskService.setAssignee(userId, boardId, taskId, stranger))
            .thenThrow(AssigneeNotMemberException(stranger, boardId))

        mockMvc.perform(
            put("$basePath/$taskId/assignee")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"userId":"$stranger"}""")
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `PUT assignee on a board the user is not a member of returns 403`() {
        val target = UUID.fromString("00000000-0000-0000-0000-0000000000cc")
        whenever(backlogTaskService.setAssignee(userId, boardId, taskId, target))
            .thenThrow(BoardAccessDeniedException(userId, boardId))

        mockMvc.perform(
            put("$basePath/$taskId/assignee")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"userId":"$target"}""")
        )
            .andExpect(status().isForbidden)
    }

    @Test
    fun `DELETE tasks-id returns 204`() {
        mockMvc.perform(delete("$basePath/$taskId").with(authentication(auth)).with(csrf()))
            .andExpect(status().isNoContent)
    }

    @Test
    fun `DELETE tasks-id returns 404 when task not found`() {
        doThrow(NoSuchElementException("not found")).whenever(backlogTaskService).deleteTask(any(), any(), any())

        mockMvc.perform(delete("$basePath/$taskId").with(authentication(auth)).with(csrf()))
            .andExpect(status().isNotFound)
    }

    @Test
    fun `PATCH tasks-id-reorder returns 200 with updated task`() {
        whenever(backlogTaskService.reorderTask(eq(userId), eq(boardId), eq(taskId), any())).thenReturn(aTask())

        mockMvc.perform(
            patch("$basePath/$taskId/reorder")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"afterId":null,"beforeId":null}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value(taskId.toString()))
            .andExpect(jsonPath("$.sortKey").exists())
    }

    @Test
    fun `PATCH tasks-id-reorder returns 404 when task not found`() {
        whenever(backlogTaskService.reorderTask(any(), any(), any(), any()))
            .thenThrow(NoSuchElementException("not found"))

        mockMvc.perform(
            patch("$basePath/$taskId/reorder")
                .with(authentication(auth))
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"afterId":null,"beforeId":null}""")
        )
            .andExpect(status().isNotFound)
    }
}
