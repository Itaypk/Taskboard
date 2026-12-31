package dev.itayp.tasker.controller

import dev.itayp.tasker.config.SecurityConfiguration
import dev.itayp.tasker.model.BoardRole
import dev.itayp.tasker.model.BoardSummary
import dev.itayp.tasker.model.request.UpdateBoardRequest
import dev.itayp.tasker.security.TaskerPrincipal
import dev.itayp.tasker.service.BoardMembershipService
import dev.itayp.tasker.service.BoardOwnerRequiredException
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.BoardAccessDeniedException
import dev.itayp.tasker.service.BoardService
import dev.itayp.tasker.service.LastBoardException
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.verify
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

@WebMvcTest(BoardController::class)
@Import(SecurityConfiguration::class)
class BoardControllerTest(@Autowired val mockMvc: MockMvc) {

    @MockitoBean
    lateinit var boardService: BoardService

    @MockitoBean
    lateinit var backlogTaskService: BacklogTaskService

    @MockitoBean
    lateinit var boardMembershipService: BoardMembershipService

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000099")
    private val boardId = UUID.fromString("00000000-0000-0000-0000-000000000003")

    private val auth = UsernamePasswordAuthenticationToken(
        TaskerPrincipal(userId),
        null,
        listOf(SimpleGrantedAuthority("ROLE_USER")),
    )

    @Test
    fun `GET boards returns the user's boards with their open-task counts`() {
        val emptyBoardId = UUID.randomUUID()
        whenever(backlogTaskService.countOpenTasksPerBoard(userId)).thenReturn(mapOf(boardId to 14))
        whenever(boardService.listBoardsForUser(userId)).thenReturn(listOf(
            BoardSummary(
                id = boardId,
                name = "My tasks",
                role = BoardRole.OWNER,
                createdAt = Instant.parse("2026-01-01T00:00:00Z"),
            ),
            BoardSummary(emptyBoardId, "Empty", BoardRole.OWNER, Instant.parse("2026-01-02T00:00:00Z")),
        ))

        mockMvc.perform(get("/api/v1/boards").with(authentication(auth)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].id").value(boardId.toString()))
            .andExpect(jsonPath("$[0].name").value("My tasks"))
            .andExpect(jsonPath("$[0].role").value("OWNER"))
            .andExpect(jsonPath("$[0].openTaskCount").value(14))
            .andExpect(jsonPath("$[1].openTaskCount").value(0))
    }

    @Test
    fun `GET boards unauthenticated returns 401`() {
        mockMvc.perform(get("/api/v1/boards"))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `POST boards returns 201 with the created board`() {
        whenever(boardService.createBoard(eq(userId), eq("Work")))
            .thenReturn(BoardSummary(boardId, "Work", BoardRole.OWNER, Instant.parse("2026-01-01T00:00:00Z")))

        mockMvc.perform(
            post("/api/v1/boards")
                .with(authentication(auth)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Work"}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.id").value(boardId.toString()))
            .andExpect(jsonPath("$.name").value("Work"))
    }

    @Test
    fun `POST boards rejects a blank name with 400`() {
        mockMvc.perform(
            post("/api/v1/boards")
                .with(authentication(auth)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"   "}""")
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `POST boards duplicate returns 201 with the new board`() {
        whenever(boardService.duplicateBoard(eq(userId), eq(boardId), eq("Work (copy)"), eq(true)))
            .thenReturn(BoardSummary(UUID.randomUUID(), "Work (copy)", BoardRole.OWNER, Instant.parse("2026-01-01T00:00:00Z")))

        mockMvc.perform(
            post("/api/v1/boards/$boardId/duplicate")
                .with(authentication(auth)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Work (copy)","resetTaskStatus":true}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.name").value("Work (copy)"))
            .andExpect(jsonPath("$.role").value("OWNER"))
    }

    @Test
    fun `POST boards duplicate rejects a blank name with 400`() {
        mockMvc.perform(
            post("/api/v1/boards/$boardId/duplicate")
                .with(authentication(auth)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"   "}""")
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `PATCH boards updates the name and mascot`() {
        whenever(boardService.updateBoard(userId, boardId, UpdateBoardRequest("Renamed", "mr_roboto", aiEnabled = false)))
            .thenReturn(BoardSummary(boardId, "Renamed", BoardRole.OWNER, Instant.parse("2026-01-01T00:00:00Z"), mascot = "mr_roboto", aiEnabled = false))

        mockMvc.perform(
            patch("/api/v1/boards/$boardId")
                .with(authentication(auth)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Renamed","mascot":"mr_roboto","aiEnabled":false}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.name").value("Renamed"))
            .andExpect(jsonPath("$.mascot").value("mr_roboto"))
            .andExpect(jsonPath("$.aiEnabled").value(false))
            .andExpect(jsonPath("$.externalAiEnabled").value(true))
    }

    @Test
    fun `PATCH boards may leave the name out, but not blank`() {
        whenever(boardService.updateBoard(userId, boardId, UpdateBoardRequest(externalAiEnabled = false)))
            .thenReturn(BoardSummary(boardId, "Team", BoardRole.OWNER, Instant.parse("2026-01-01T00:00:00Z"), externalAiEnabled = false))

        fun patchWith(body: String) = mockMvc.perform(
            patch("/api/v1/boards/$boardId")
                .with(authentication(auth)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
        )
        patchWith("""{"externalAiEnabled":false}""").andExpect(status().isOk).andExpect(jsonPath("$.name").value("Team"))
        patchWith("""{"name":"  "}""").andExpect(status().isBadRequest)
    }

    @Test
    fun `PATCH boards by a non-owner returns 403`() {
        doThrow(BoardOwnerRequiredException()).whenever(boardService).updateBoard(any(), any(), any())

        mockMvc.perform(
            patch("/api/v1/boards/$boardId")
                .with(authentication(auth)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Renamed"}""")
        )
            .andExpect(status().isForbidden)
    }

    @Test
    fun `PUT default makes the board the caller's default`() {
        mockMvc.perform(put("/api/v1/boards/$boardId/default").with(authentication(auth)).with(csrf()))
            .andExpect(status().isNoContent)

        verify(boardMembershipService).setDefaultBoard(userId, boardId)
    }

    @Test
    fun `PUT default on someone else's board returns 403`() {
        doThrow(BoardAccessDeniedException(userId, boardId)).whenever(boardMembershipService).setDefaultBoard(userId, boardId)

        mockMvc.perform(put("/api/v1/boards/$boardId/default").with(authentication(auth)).with(csrf()))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `DELETE boards returns 204`() {
        mockMvc.perform(delete("/api/v1/boards/$boardId").with(authentication(auth)).with(csrf()))
            .andExpect(status().isNoContent)
    }

    @Test
    fun `DELETE the last board returns 409`() {
        doThrow(LastBoardException()).whenever(boardService).deleteBoard(userId, boardId)

        mockMvc.perform(delete("/api/v1/boards/$boardId").with(authentication(auth)).with(csrf()))
            .andExpect(status().isConflict)
    }
}
