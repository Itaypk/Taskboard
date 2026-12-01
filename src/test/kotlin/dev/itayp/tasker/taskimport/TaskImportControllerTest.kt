package dev.itayp.tasker.taskimport

import dev.itayp.tasker.config.SecurityConfiguration
import dev.itayp.tasker.security.TaskerPrincipal
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

@WebMvcTest(TaskImportController::class)
@Import(SecurityConfiguration::class)
class TaskImportControllerTest(@Autowired val mockMvc: MockMvc) {

    @MockitoBean
    lateinit var importService: TaskImportService

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000099")
    private val boardId = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val auth = UsernamePasswordAuthenticationToken(TaskerPrincipal(userId), null, listOf(SimpleGrantedAuthority("ROLE_USER")))
    private val file = MockMultipartFile("file", "Groceries.csv", "text/csv", "TYPE,CONTENT\ntask,Milk\n".toByteArray())

    private val report = TaskImportReport(
        imported = false, format = "todoist-csv", target = TaskImportReport.TargetKind.EXISTING_BOARD,
        boardId = boardId, boardName = "My tasks", tasks = 1, duplicates = 0, tasksWithLeftovers = 0,
        truncatedTasks = 0, newCategories = listOf("Imported"), newTags = emptyList(),
        duplicateTitles = emptyList(), leftoverTitles = emptyList(), truncatedTitles = emptyList(),
    )

    @Test
    fun `passes the upload and options to the service and returns the summary`() {
        whenever(
            importService.import(
                eq(userId),
                argThat {
                    fileName == "Groceries.csv" && format == "todoist-csv" && this.boardId == this@TaskImportControllerTest.boardId &&
                        includeDuplicates && !confirm && content.decodeToString().startsWith("TYPE,CONTENT")
                },
            ),
        ).thenReturn(report)

        mockMvc.perform(
            multipart("/api/v1/imports").file(file)
                .param("format", "todoist-csv").param("boardId", boardId.toString()).param("includeDuplicates", "true")
                .with(authentication(auth)).with(csrf()),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.tasks").value(1))
            .andExpect(jsonPath("$.target").value("EXISTING_BOARD"))
            .andExpect(jsonPath("$.newCategories[0]").value("Imported"))
    }

    @Test
    fun `answers a rejected import with 400 and its code`() {
        whenever(importService.import(eq(userId), any()))
            .thenThrow(TaskImportException(TaskImportErrorCode.UNREADABLE_FILE, "Not a Todoist CSV export"))

        mockMvc.perform(multipart("/api/v1/imports").file(file).param("format", "todoist-csv").with(authentication(auth)).with(csrf()))
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.code").value("UNREADABLE_FILE"))
            .andExpect(jsonPath("$.detail").value("Not a Todoist CSV export"))
    }

    @Test
    fun `requires a session and a CSRF token`() {
        mockMvc.perform(multipart("/api/v1/imports").file(file).param("format", "todoist-csv").with(csrf()))
            .andExpect(status().isUnauthorized)
        mockMvc.perform(multipart("/api/v1/imports").file(file).param("format", "todoist-csv").with(authentication(auth)))
            .andExpect(status().isForbidden)
    }
}
