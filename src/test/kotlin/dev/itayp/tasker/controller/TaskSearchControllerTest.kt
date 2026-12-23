package dev.itayp.tasker.controller

import dev.itayp.tasker.config.SecurityConfiguration
import dev.itayp.tasker.security.TaskerPrincipal
import dev.itayp.tasker.service.TaskSearchResult
import dev.itayp.tasker.service.TaskSearchService
import org.junit.jupiter.api.Test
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

@WebMvcTest(TaskSearchController::class)
@Import(SecurityConfiguration::class)
class TaskSearchControllerTest(@Autowired val mockMvc: MockMvc) {

    @MockitoBean
    lateinit var taskSearchService: TaskSearchService

    private val userId = UUID.randomUUID()
    private val auth = UsernamePasswordAuthenticationToken(
        TaskerPrincipal(userId), null, listOf(SimpleGrantedAuthority("ROLE_USER")),
    )

    private fun search(query: String) = post("/api/v1/task-search")
        .contentType(MediaType.APPLICATION_JSON)
        .content("""{"query":"$query"}""")
        .with(csrf())

    @Test
    fun `searches as the signed-in user`() {
        whenever(taskSearchService.search(userId, "passport")).thenReturn(TaskSearchResult(emptyList(), truncated = true))

        mockMvc.perform(search("passport").with(authentication(auth)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.hits").isEmpty)
            .andExpect(jsonPath("$.truncated").value(true))
    }

    @Test
    fun `refuses an overlong query`() {
        mockMvc.perform(search("x".repeat(201)).with(authentication(auth))).andExpect(status().isBadRequest)
    }

    @Test
    fun `needs a session`() {
        mockMvc.perform(search("passport")).andExpect(status().isUnauthorized)
        mockMvc.perform(get("/api/v1/task-search/recent")).andExpect(status().isUnauthorized)
    }
}
