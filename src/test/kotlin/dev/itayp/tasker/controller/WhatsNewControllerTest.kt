package dev.itayp.tasker.controller

import dev.itayp.tasker.config.SecurityConfiguration
import dev.itayp.tasker.security.TaskerPrincipal
import dev.itayp.tasker.service.UserSettingsService
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

@WebMvcTest(WhatsNewController::class)
@Import(SecurityConfiguration::class)
class WhatsNewControllerTest(@Autowired val mockMvc: MockMvc) {

    @MockitoBean lateinit var userSettingsService: UserSettingsService

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000099")
    private val auth = UsernamePasswordAuthenticationToken(
        TaskerPrincipal(userId), null, listOf(SimpleGrantedAuthority("ROLE_USER")),
    )

    @Test
    fun `marks the page seen for the signed-in user`() {
        mockMvc.perform(post("/api/v1/whats-new/seen").with(authentication(auth)).with(csrf()))
            .andExpect(status().isNoContent)
        verify(userSettingsService).markWhatsNewSeen(userId)
    }

    @Test
    fun `an anonymous visitor has nothing to mark`() {
        mockMvc.perform(post("/api/v1/whats-new/seen").with(csrf())).andExpect(status().isUnauthorized)
        verify(userSettingsService, never()).markWhatsNewSeen(any())
    }
}
