package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.ratelimit.InMemoryRateLimiter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

class RedirectUriRulesTest {

    @ParameterizedTest
    @ValueSource(
        strings = [
            "https://claude.ai/api/mcp/auth_callback", "http://localhost/callback", "http://localhost:6274/oauth/callback",
            "http://127.0.0.1:53682/callback", "http://[::1]/callback", "cursor://anysphere.cursor-retrieval/oauth/callback",
        ],
    )
    fun `accepts what MCP clients use`(uri: String) {
        assertThat(RedirectUriRules.problem(listOf(uri))).isNull()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "http://client.example/callback", "https://client.example/callback#x", "javascript:alert(1)",
            "data:text/html,x", "file:///etc/passwd", "/relative", "https:///no-host",
        ],
    )
    fun `refuses what we wouldn't send a code to`(uri: String) {
        assertThat(RedirectUriRules.problem(listOf(uri))).isNotNull()
    }

    @Test
    fun `requires at least one and at most ten`() {
        assertThat(RedirectUriRules.problem(emptyList())).isNotNull()
        assertThat(RedirectUriRules.problem(null)).isNotNull()
        assertThat(RedirectUriRules.problem(List(11) { "https://client.example/$it" })).isNotNull()
    }
}

class ClientRegistrationRateLimitFilterTest {

    private fun register(filter: ClientRegistrationRateLimitFilter, ip: String, path: String = "/oauth2/register"): MockHttpServletResponse {
        val request = MockHttpServletRequest("POST", path).apply { remoteAddr = ip }
        return MockHttpServletResponse().also { filter.doFilter(request, it, MockFilterChain()) }
    }

    @Test
    fun `limits registrations per IP and overall`() {
        val filter = ClientRegistrationRateLimitFilter(
            "/oauth2/register",
            perIp = InMemoryRateLimiter(2, 60_000),
            overall = InMemoryRateLimiter(3, 60_000),
        )

        assertThat(register(filter, "198.51.100.1").status).isEqualTo(200)
        assertThat(register(filter, "198.51.100.1").status).isEqualTo(200)
        val refused = register(filter, "198.51.100.1")
        assertThat(refused.status).isEqualTo(429)
        assertThat(refused.contentAsString).contains("\"error\"")

        assertThat(register(filter, "198.51.100.2").status).isEqualTo(200)
        assertThat(register(filter, "198.51.100.3").status).isEqualTo(429)
    }

    @Test
    fun `counts a request however its path is spelled`() {
        val filter = ClientRegistrationRateLimitFilter("/oauth2/register", InMemoryRateLimiter(0, 60_000), InMemoryRateLimiter(0, 60_000))
        assertThat(register(filter, "198.51.100.1", path = "/oauth2/%72egister").status).isEqualTo(429)
        assertThat(register(filter, "198.51.100.1", path = "/oauth2/register;x=y").status).isEqualTo(429)
    }

    @Test
    fun `leaves other paths alone`() {
        val filter = ClientRegistrationRateLimitFilter("/oauth2/register", InMemoryRateLimiter(0, 60_000), InMemoryRateLimiter(0, 60_000))
        assertThat(register(filter, "198.51.100.1", path = "/oauth2/token").status).isEqualTo(200)
    }
}
