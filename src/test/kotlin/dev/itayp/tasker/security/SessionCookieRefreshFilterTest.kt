package dev.itayp.tasker.security

import jakarta.servlet.FilterChain
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.springframework.http.HttpHeaders
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.session.web.http.DefaultCookieSerializer
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class SessionCookieRefreshFilterTest {

    private val now = Instant.parse("2026-12-04T12:00:00Z")
    private val serializer = DefaultCookieSerializer().apply { setCookieMaxAge(Duration.ofDays(30).seconds.toInt()) }
    private val filter = SessionCookieRefreshFilter(Clock.fixed(now, ZoneOffset.UTC), serializer)

    @Test
    fun `an existing session without a refresh stamp gets its cookie re-issued with a fresh Max-Age`() {
        val session = MockHttpSession()
        val response = run(requestWith(session))

        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE))
            .singleElement()
            .satisfies({ assertThat(it).startsWith("SESSION=").contains("Max-Age=2592000") })
        assertThat(session.getAttribute(SessionCookieRefreshFilter.REFRESHED_AT_ATTRIBUTE)).isEqualTo(now.epochSecond)
    }

    @Test
    fun `a cookie refreshed within the last day is left alone`() {
        val session = MockHttpSession().apply {
            setAttribute(SessionCookieRefreshFilter.REFRESHED_AT_ATTRIBUTE, now.minus(Duration.ofHours(23)).epochSecond)
        }

        assertThat(run(requestWith(session)).getHeaders(HttpHeaders.SET_COOKIE)).isEmpty()
    }

    @Test
    fun `a cookie refreshed a day ago or more is re-issued`() {
        val session = MockHttpSession().apply {
            setAttribute(SessionCookieRefreshFilter.REFRESHED_AT_ATTRIBUTE, now.minus(Duration.ofDays(1)).epochSecond)
        }

        assertThat(run(requestWith(session)).getHeaders(HttpHeaders.SET_COOKIE)).anyMatch { it.startsWith("SESSION=") }
        assertThat(session.getAttribute(SessionCookieRefreshFilter.REFRESHED_AT_ATTRIBUTE)).isEqualTo(now.epochSecond)
    }

    @Test
    fun `a request without a valid requested session is not touched`() {
        // A brand-new session gets its cookie from Spring Session itself; an unknown id has none to extend.
        val request = MockHttpServletRequest().apply {
            setSession(MockHttpSession())
            isRequestedSessionIdValid = false
        }

        assertThat(run(request).getHeaders(HttpHeaders.SET_COOKIE)).isEmpty()
    }

    @Test
    fun `a session whose id changed during the request is left to Spring Session`() {
        // A login rotates the id; Spring Session writes the new cookie, and a second one with the
        // old id would contradict it.
        val request = requestWith(MockHttpSession())
        val response = MockHttpServletResponse()

        filter.doFilter(request, response) { req, _ -> (req as MockHttpServletRequest).changeSessionId() }

        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty()
    }

    @Test
    fun `a session invalidated during the request is not refreshed`() {
        val session = MockHttpSession()
        val response = MockHttpServletResponse()

        filter.doFilter(requestWith(session), response) { _, _ -> session.invalidate() }

        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).isEmpty()
    }

    @Test
    fun `the cookie is added before a body that fills its Content-Length commits the response`() {
        // Static files and ETagged API responses set Content-Length; writing that many bytes
        // commits the response, after which a header would be dropped silently.
        val response = MockHttpServletResponse()

        filter.doFilter(requestWith(MockHttpSession()), response) { _, res ->
            res.setContentLength(2)
            res.outputStream.write("{}".toByteArray())
            res.flushBuffer()
        }

        assertThat(response.getHeaders(HttpHeaders.SET_COOKIE)).anyMatch { it.startsWith("SESSION=") }
    }

    @Test
    fun `the chain is always invoked`() {
        val chain = mock<FilterChain>()
        filter.doFilter(requestWith(MockHttpSession()), MockHttpServletResponse(), chain)
        verify(chain).doFilter(any(), any())
    }

    private fun requestWith(session: MockHttpSession) = MockHttpServletRequest().apply {
        setSession(session)
        isRequestedSessionIdValid = true
    }

    private fun run(request: MockHttpServletRequest): MockHttpServletResponse =
        MockHttpServletResponse().also { filter.doFilter(request, it, mock<FilterChain>()) }
}
