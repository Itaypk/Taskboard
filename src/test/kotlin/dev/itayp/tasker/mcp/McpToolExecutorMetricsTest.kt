package dev.itayp.tasker.mcp

import dev.itayp.tasker.ai.access.AiAccessService
import dev.itayp.tasker.security.ApiTokenAuthenticationFilter
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.validation.Validation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

class McpToolExecutorMetricsTest {

    private val registry = SimpleMeterRegistry()

    private fun tool(name: String, scope: McpToolScope) = McpTool(
        name, name, "", emptyMap(), emptyMap(), scope,
        readOnly = scope == McpToolScope.READ, destructive = false, idempotent = true, openWorld = false,
    ) { _, _ -> mapOf("ok" to true) }

    private val executor = McpToolExecutor(
        mock<BacklogMcpTools> { on { all } doReturn listOf(tool("list_boards", McpToolScope.READ), tool("create_task", McpToolScope.WRITE)) },
        JsonMapper.builder().build(),
        Validation.buildDefaultValidatorFactory().validator,
        registry,
        mock<AiAccessService> {
            on { isExternalAiEnabledForUser(any()) } doReturn true
            on { externalAiAllowedBoardIds(any()) } doReturn emptySet()
        },
    ).also { it.bindMetrics() }

    private fun count(tool: String, outcome: String, client: String): Double? =
        registry.find(McpToolExecutor.METRIC).tags("tool", tool, "outcome", outcome, "client", client).counter()?.count()

    @Test
    fun `every tool, outcome and client exists at zero before any call, so the first call is visible to increase()`() {
        McpClients.BUCKETS.forEach { client ->
            listOf("ok", "refused", "ai_off", "failure").forEach { outcome ->
                assertThat(count("list_boards", outcome, client)).isEqualTo(0.0)
                assertThat(count("create_task", outcome, client)).isEqualTo(0.0)
            }
            assertThat(count("create_task", "denied", client)).isEqualTo(0.0)
        }
    }

    @Test
    fun `a read tool is never pre-registered as denied, since every token can read`() {
        assertThat(count("list_boards", "denied", "claude")).isNull()
    }

    @Test
    fun `a call increments its own series only`() {
        val caller = McpCaller(UUID.randomUUID(), setOf(McpToolScope.READ.authority), client = "claude")

        executor.call(caller, "list_boards", emptyMap())

        assertThat(count("list_boards", "ok", "claude")).isEqualTo(1.0)
        assertThat(count("list_boards", "ok", "cursor")).isEqualTo(0.0)
    }

    @Test
    fun `a scope refusal tells an API token to make a new token, and a connected app to reconnect`() {
        val token = McpCaller(UUID.randomUUID(), setOf(McpToolScope.READ.authority), client = "claude")
        val app = token.copy(authorities = token.authorities + ApiTokenAuthenticationFilter.CONNECTED_APP)

        assertThat(executor.call(token, "create_task", emptyMap()).text).contains("create one in Settings → Connections")
        assertThat(executor.call(app, "create_task", emptyMap()).text)
            .contains("Connected apps", "connect it again")
            .doesNotContain("create one")
    }
}
