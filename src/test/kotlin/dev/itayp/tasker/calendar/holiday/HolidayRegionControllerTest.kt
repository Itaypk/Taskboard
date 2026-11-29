package dev.itayp.tasker.calendar.holiday

import dev.itayp.tasker.config.SecurityConfiguration
import dev.itayp.tasker.controller.ApiExceptionHandler
import dev.itayp.tasker.security.TaskerPrincipal
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

@WebMvcTest(HolidayRegionController::class)
@Import(SecurityConfiguration::class, ApiExceptionHandler::class)
class HolidayRegionControllerTest {

    @Autowired lateinit var mockMvc: MockMvc
    @MockitoBean lateinit var service: HolidayCalendarService

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val auth = authentication(
        UsernamePasswordAuthenticationToken(TaskerPrincipal(userId), null, listOf(SimpleGrantedAuthority("ROLE_USER"))),
    )
    private val view = HolidayRegionsView(regions = listOf("IL"), available = listOf("DE", "IL", "US"), suggested = "IL")

    @Test
    fun `shows the user's regions`() {
        whenever(service.view(userId)).thenReturn(view)

        mockMvc.perform(get("/api/v1/holiday-regions").with(auth))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.regions[0]").value("IL"))
            .andExpect(jsonPath("$.suggested").value("IL"))
    }

    @Test
    fun `replaces the regions, and refuses an unknown one`() {
        whenever(service.update(userId, listOf("IL", "US"))).thenReturn(view)
        whenever(service.update(eq(userId), eq(listOf("XX")))).thenThrow(InvalidHolidayRegionsException("Unknown region: XX"))
        val request = { body: String ->
            put("/api/v1/holiday-regions").with(auth).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body)
        }

        mockMvc.perform(request("""{"regions":["IL","US"]}""")).andExpect(status().isOk)
        mockMvc.perform(request("""{"regions":["XX"]}""")).andExpect(status().isBadRequest)
        mockMvc.perform(request("""{"regions":["A","B","C","D","E","F","G","H","I","J","K"]}""")).andExpect(status().isBadRequest)
    }

    @Test
    fun `is 404 when the instance has holidays off`() {
        whenever(service.view(userId)).thenThrow(HolidayCalendarsDisabledException())

        mockMvc.perform(get("/api/v1/holiday-regions").with(auth)).andExpect(status().isNotFound)
    }

    @Test
    fun `needs a session and a CSRF token`() {
        mockMvc.perform(get("/api/v1/holiday-regions")).andExpect(status().isUnauthorized)
        mockMvc.perform(
            put("/api/v1/holiday-regions").with(auth).contentType(MediaType.APPLICATION_JSON).content("""{"regions":[]}"""),
        ).andExpect(status().isForbidden)
        verify(service, never()).update(any(), any())
    }
}
