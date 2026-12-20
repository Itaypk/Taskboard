package dev.itayp.tasker

import dev.itayp.tasker.config.DEV_USER_ID
import dev.itayp.tasker.jpa.ApiTokenScope
import dev.itayp.tasker.mcp.McpVersion
import dev.itayp.tasker.service.ApiTokenService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.TestRestTemplate
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * The MCP endpoint end to end, over real HTTP and real token auth: both protocol generations
 * (2025-11-25 with `initialize`, and the stateless 2026-07-28), scope filtering, and that tool
 * errors carry the external API's details.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("dev")
class McpEndpointIntegrationTest(
    @Autowired val rest: TestRestTemplate,
    @Autowired val apiTokenService: ApiTokenService,
    @Autowired val jdbcTemplate: JdbcTemplate,
    @Autowired val jsonMapper: JsonMapper,
) {

    @AfterEach
    fun clearTokens() {
        jdbcTemplate.update("DELETE FROM api_token WHERE user_id = ?", DEV_USER_ID)
    }

    private fun mintToken(scope: String): String =
        apiTokenService.createToken(DEV_USER_ID, "mcp-test", scope).plaintext

    // --- 2025-11-25 and earlier: initialize, then plain JSON-RPC ---

    private fun legacy(token: String?, method: String, params: Map<String, Any?>): ResponseEntity<String> {
        val headers = HttpHeaders().apply {
            contentType = MediaType.APPLICATION_JSON
            set(HttpHeaders.ACCEPT, "application/json, text/event-stream")
            set("MCP-Protocol-Version", LEGACY_VERSION)
            token?.let { setBearerAuth(it) }
        }
        val body = mapOf("jsonrpc" to "2.0", "id" to 1, "method" to method, "params" to params)
        return rest.postForEntity("/mcp", HttpEntity(jsonMapper.writeValueAsString(body), headers), String::class.java)
    }

    // --- 2026-07-28: no initialize, everything on each request ---

    private fun modern(token: String, method: String, params: Map<String, Any?>, name: String? = null): ResponseEntity<String> {
        val headers = HttpHeaders().apply {
            contentType = MediaType.APPLICATION_JSON
            set(HttpHeaders.ACCEPT, "application/json, text/event-stream")
            set("MCP-Protocol-Version", MODERN_VERSION)
            set("Mcp-Method", method)
            name?.let { set("Mcp-Name", it) }
            set(HttpHeaders.USER_AGENT, "integration-test")
            setBearerAuth(token)
        }
        val meta = mapOf(
            "io.modelcontextprotocol/protocolVersion" to MODERN_VERSION,
            "io.modelcontextprotocol/clientCapabilities" to emptyMap<String, Any>(),
            "io.modelcontextprotocol/clientInfo" to mapOf("name" to "claude-code", "version" to "1.0"),
        )
        val body = mapOf("jsonrpc" to "2.0", "id" to 1, "method" to method, "params" to params + ("_meta" to meta))
        return rest.postForEntity("/mcp", HttpEntity(jsonMapper.writeValueAsString(body), headers), String::class.java)
    }

    private fun result(response: ResponseEntity<String>): JsonNode {
        assertThat(response.statusCode).describedAs(response.body).isEqualTo(HttpStatus.OK)
        val body = response.body!!.let { text ->
            // A server may answer as a one-event SSE stream; take its data line.
            if (text.trimStart().startsWith("{")) text else text.lineSequence().first { it.startsWith("data:") }.removePrefix("data:")
        }
        val node = jsonMapper.readTree(body)
        assertThat(node.has("error")).describedAs(body).isFalse()
        return node["result"]
    }

    private fun tools(result: JsonNode): List<JsonNode> = (0 until result["tools"].size()).map { result["tools"][it] }

    private fun toolNames(result: JsonNode): List<String> = tools(result).map { it["name"].asString() }

    @Test
    fun `no token is a 401`() {
        assertThat(legacy(null, "tools/list", emptyMap()).statusCode).isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `a session cookie does not authenticate the MCP endpoint`() {
        val sessionCookie = rest.postForEntity("/api/auth/dev-login", null, String::class.java)
            .headers[HttpHeaders.SET_COOKIE]!!.first { it.startsWith("SESSION=") }.substringBefore(";")
        val headers = HttpHeaders().apply {
            contentType = MediaType.APPLICATION_JSON
            set(HttpHeaders.ACCEPT, "application/json, text/event-stream")
            add(HttpHeaders.COOKIE, sessionCookie)
        }
        val body = """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}"""
        assertThat(rest.postForEntity("/mcp", HttpEntity(body, headers), String::class.java).statusCode)
            .isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `a legacy client can initialize`() {
        val result = result(
            legacy(
                mintToken(ApiTokenScope.READ), "initialize",
                mapOf(
                    "protocolVersion" to LEGACY_VERSION,
                    "capabilities" to emptyMap<String, Any>(),
                    "clientInfo" to mapOf("name" to "test", "version" to "1"),
                ),
            ),
        )
        assertThat(result["protocolVersion"].asString()).isEqualTo(LEGACY_VERSION)
        assertThat(result["capabilities"].has("tools")).isTrue()
        assertThat(result["instructions"].asString()).contains("get_profile")
        assertThat(result["serverInfo"]["version"].asString()).startsWith("${McpVersion.CONTRACT}+")
    }

    @Test
    fun `tools are listed by the token's scope, with every hint explicit`() {
        val read = toolNames(result(legacy(mintToken(ApiTokenScope.READ), "tools/list", emptyMap())))
        assertThat(read).containsExactlyInAnyOrder(
            "get_profile", "list_boards", "list_categories", "list_tags", "search_tasks", "get_task",
        )

        val write = toolNames(result(legacy(mintToken(ApiTokenScope.WRITE), "tools/list", emptyMap())))
        assertThat(write).contains("create_task", "update_task", "complete_task", "archive_task")
        assertThat(write).doesNotContain("get_week_plan", "submit_week_plan", "cancel_event")

        val plan = result(legacy(mintToken(ApiTokenScope.PLAN), "tools/list", emptyMap()))
        assertThat(tools(plan)).hasSize(13)
        tools(plan).forEach { tool ->
            assertThat(tool["title"].asString()).isNotBlank()
            listOf("readOnlyHint", "destructiveHint", "idempotentHint", "openWorldHint").forEach { hint ->
                assertThat(tool["annotations"][hint].isBoolean).describedAs("${tool["name"]} $hint").isTrue()
            }
        }
    }

    @Test
    fun `a legacy client creates and completes a task`() {
        val token = mintToken(ApiTokenScope.WRITE)
        val created = result(legacy(token, "tools/call", mapOf("name" to "create_task", "arguments" to mapOf("title" to "MCP task"))))
        assertThat(created["isError"]?.asBoolean() ?: false).describedAs(created.toString()).isFalse()
        val task = created["structuredContent"]
        assertThat(task["title"].asString()).isEqualTo("MCP task")

        val completed = result(
            legacy(token, "tools/call", mapOf("name" to "complete_task", "arguments" to mapOf("taskId" to task["id"].asString()))),
        )
        assertThat(completed["structuredContent"]["status"].asString()).isEqualTo("done")
    }

    @Test
    fun `a tool beyond the token's scope answers with the scope it needs`() {
        val result = result(
            legacy(mintToken(ApiTokenScope.READ), "tools/call", mapOf("name" to "create_task", "arguments" to mapOf("title" to "x"))),
        )
        assertThat(result["isError"].asBoolean()).isTrue()
        assertThat(result["content"][0]["text"].asString()).contains("scope: write")
    }

    @Test
    fun `a refused call is a tool error with the external API's detail`() {
        val result = result(
            legacy(
                mintToken(ApiTokenScope.WRITE), "tools/call",
                mapOf("name" to "create_task", "arguments" to mapOf("title" to "x", "deadline" to "next week")),
            ),
        )
        assertThat(result["isError"].asBoolean()).isTrue()
        assertThat(result["content"][0]["text"].asString()).isEqualTo("'deadline' must be YYYY-MM-DD.")
    }

    @Test
    fun `an update from a stale version saves nothing and says how to recover`() {
        val token = mintToken(ApiTokenScope.WRITE)
        val task = result(legacy(token, "tools/call", mapOf("name" to "create_task", "arguments" to mapOf("title" to "Versioned"))))["structuredContent"]
        val version = task["version"].asLong()

        val result = result(
            legacy(
                token, "tools/call",
                mapOf(
                    "name" to "update_task",
                    "arguments" to mapOf("taskId" to task["id"].asString(), "title" to "Renamed", "expectedVersion" to version + 1),
                ),
            ),
        )
        assertThat(result["isError"].asBoolean()).isTrue()
        assertThat(result["content"][0]["text"].asString()).contains("Nothing was saved", "expectedVersion")
    }

    @Test
    fun `a 2026-07-28 client lists and calls tools without initializing`() {
        val token = mintToken(ApiTokenScope.WRITE)
        val tools = toolNames(result(modern(token, "tools/list", emptyMap())))
        assertThat(tools).contains("create_task").doesNotContain("submit_week_plan")

        val profile = result(modern(token, "tools/call", mapOf("name" to "get_profile", "arguments" to emptyMap<String, Any>()), name = "get_profile"))
        assertThat(profile["structuredContent"]["tokenScope"].asString()).isEqualTo("write")
    }

    private companion object {
        const val LEGACY_VERSION = "2025-11-25"
        const val MODERN_VERSION = "2026-07-28"
    }
}
