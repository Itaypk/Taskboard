package dev.itayp.tasker.controller

import dev.itayp.tasker.config.SecurityConfiguration
import dev.itayp.tasker.notification.digest.DailyDigestUnsubscribeService
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@WebMvcTest(DailyDigestUnsubscribeController::class)
@Import(SecurityConfiguration::class)
class DailyDigestUnsubscribeControllerTest {

    @Autowired lateinit var mockMvc: MockMvc
    @MockitoBean lateinit var unsubscribeService: DailyDigestUnsubscribeService

    @Test
    fun `a one-click POST works without a session or CSRF token`() {
        whenever(unsubscribeService.unsubscribe("tok")).thenReturn(true)

        // What mail providers send (RFC 8058): a form body, the token in the URL from the header.
        mockMvc.perform(
            post("/api/digest/unsubscribe").param("token", "tok")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .content("List-Unsubscribe=One-Click"),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
    }

    @Test
    fun `an unknown token reports failure`() {
        whenever(unsubscribeService.unsubscribe(any())).thenReturn(false)

        mockMvc.perform(post("/api/digest/unsubscribe").param("token", "nope"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(false))
    }

    @Test
    fun `a GET changes nothing and redirects to the confirm page`() {
        mockMvc.perform(get("/api/digest/unsubscribe").param("token", "a b&c"))
            .andExpect(status().isFound)
            .andExpect(header().string("Location", "/digest/unsubscribe?token=a+b%26c"))

        verify(unsubscribeService, never()).unsubscribe(any())
    }
}
