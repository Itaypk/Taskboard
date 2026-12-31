package dev.itayp.tasker

import dev.itayp.tasker.config.DEV_USER_ID
import dev.itayp.tasker.jpa.ApiTokenScope
import dev.itayp.tasker.mcp.McpVersion
import dev.itayp.tasker.model.request.CreateBacklogTaskRequest
import dev.itayp.tasker.model.request.UpdateBoardRequest
import dev.itayp.tasker.service.ApiTokenService
import dev.itayp.tasker.service.BacklogTaskCategoryService
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.BoardService
import dev.itayp.tasker.service.UserAuthService
import io.micrometer.core.instrument.MeterRegistry
import io.modelcontextprotocol.json.schema.jackson3.DefaultJsonSchemaValidator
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
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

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
    @Autowired val boardService: BoardService,
    @Autowired val categoryService: BacklogTaskCategoryService,
    @Autowired val backlogTaskService: BacklogTaskService,
    @Autowired val userAuthService: UserAuthService,
    @Autowired val meterRegistry: MeterRegistry,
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
    fun `requests to the MCP endpoint are tagged with its path, not UNKNOWN`() {
        fun count() = meterRegistry.find("http.server.requests").tags("uri", "/mcp", "status", "401").timer()?.count() ?: 0
        val before = count()

        legacy(null, "tools/list", emptyMap())

        // The observation stops after the response is written, so give it a moment.
        val deadline = Instant.now().plusSeconds(5)
        while (count() == before && Instant.now().isBefore(deadline)) Thread.sleep(20)
        assertThat(count()).isEqualTo(before + 1)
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
        assertThat(result["serverInfo"]["icons"][0]["src"].asString()).isEqualTo("https://backlog.fyi/favicon-48x48.png")
    }

    @Test
    fun `a modern client discovers the server's name and icons`() {
        val result = result(modern(mintToken(ApiTokenScope.READ), "server/discover", emptyMap()))

        assertThat(result.toString()).contains("https://backlog.fyi/icon-512x512.png")
    }

    @Test
    fun `a malformed request is a plain JSON-RPC error, without a stack trace`() {
        val token = mintToken(ApiTokenScope.READ)
        fun post(body: String, accept: String) = rest.postForEntity(
            "/mcp",
            HttpEntity(
                body,
                HttpHeaders().apply {
                    contentType = MediaType.APPLICATION_JSON
                    set(HttpHeaders.ACCEPT, accept)
                    setBearerAuth(token)
                },
            ),
            String::class.java,
        )

        val unparseable = post("{", "application/json, text/event-stream")
        val wrongAccept = post("{}", "application/json")

        assertThat(unparseable.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(unparseable.body)
            .isEqualTo("""{"jsonrpc":"2.0","id":null,"error":{"code":-32600,"message":"Invalid message format"}}""")
        assertThat(wrongAccept.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(wrongAccept.body).contains("text/event-stream required").doesNotContain("stackTrace")
    }

    @Test
    fun `tools are listed by the token's scope, with every hint explicit`() {
        val read = toolNames(result(legacy(mintToken(ApiTokenScope.READ), "tools/list", emptyMap())))
        assertThat(read).containsExactlyInAnyOrder(
            "get_profile", "list_boards", "list_categories", "list_tags", "search_tasks", "get_task", "get_week_plan",
        )

        val write = toolNames(result(legacy(mintToken(ApiTokenScope.WRITE), "tools/list", emptyMap())))
        assertThat(write).contains("create_task", "update_task", "complete_task", "archive_task")
        assertThat(write).doesNotContain("submit_week_plan", "cancel_event")

        val plan = result(legacy(mintToken(ApiTokenScope.PLAN), "tools/list", emptyMap()))
        assertThat(tools(plan)).hasSize(13)
        tools(plan).forEach { tool ->
            assertThat(tool["title"].asString()).isNotBlank()
            listOf("readOnlyHint", "destructiveHint", "idempotentHint", "openWorldHint").forEach { hint ->
                assertThat(tool["annotations"][hint].isBoolean).describedAs("${tool["name"]} $hint").isTrue()
            }
        }
    }

    /**
     * Every tool's result matches its declared output schema, checked strictly: an object with
     * properties may hold no others, so a field the DTOs gain and the OpenAPI contract lacks fails
     * here. (The SDK checks results against the schema too, leniently, and turns a mismatch into a
     * tool error, so drift would otherwise surface as failed calls.)
     */
    @Test
    fun `every tool's result matches its output schema`() {
        val token = mintToken(ApiTokenScope.PLAN)
        val schemas = tools(result(legacy(token, "tools/list", emptyMap())))
            .associate { it["name"].asString() to strict(jsonMapper.convertValue(it["outputSchema"], Map::class.java)) }
        val validator = DefaultJsonSchemaValidator(jsonMapper)
        fun call(name: String, vararg arguments: Pair<String, Any?>): JsonNode {
            val outcome = result(legacy(token, "tools/call", mapOf("name" to name, "arguments" to mapOf(*arguments))))
            assertThat(outcome["isError"]?.asBoolean() ?: false).describedAs("$name: $outcome").isFalse()
            val structured = jsonMapper.convertValue(outcome["structuredContent"], Map::class.java)
            @Suppress("UNCHECKED_CAST")
            val check = validator.validate(schemas.getValue(name) as Map<String, Any>, structured)
            assertThat(check.valid()).describedAs("$name: ${check.errorMessage()}").isTrue()
            return outcome["structuredContent"]
        }

        call("get_profile")
        call("list_boards")
        call("list_categories")
        call("list_tags")
        val task = call(
            "create_task",
            "title" to "Schema check",
            "tags" to listOf("schema"),
            "priority" to "high",
            "recurrence" to mapOf("kind" to "WEEKLY", "day" to 1, "dueWithinDays" to 2),
        )
        val id = task["id"].asString()
        call("get_task", "taskId" to id)
        call("search_tasks", "q" to "Schema check")
        call("update_task", "taskId" to id, "description" to "Now with a description", "clear" to listOf("recurrence"))

        val week = call("get_week_plan", "week" to "next")
        val start = LocalDate.parse(week["weekStart"].asString()).atTime(9, 0).atZone(ZoneId.of(week["timeZone"].asString()))
        call(
            "submit_week_plan",
            "week" to "next",
            "tasks" to listOf(mapOf("taskId" to id, "slots" to listOf(mapOf("start" to start.toOffsetDateTime().toString(), "end" to start.plusHours(1).toOffsetDateTime().toString())))),
            "note" to "Checking schemas.",
        )
        call("get_week_plan", "week" to "next")
        call("submit_week_plan", "week" to "next", "tasks" to emptyList<Any>())

        call("complete_task", "taskId" to id)
        call("archive_task", "taskId" to id)
    }

    /** [schema] with `additionalProperties: false` on every object that lists its properties. */
    private fun strict(schema: Any?): Any? = when (schema) {
        is Map<*, *> -> schema.entries.associate { (key, value) -> key to strict(value) }
            .let { if ("properties" in it && "additionalProperties" !in it) it + ("additionalProperties" to false) else it }
        is List<*> -> schema.map(::strict)
        else -> schema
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
    fun `a read token reads the week plan but can't change it`() {
        val token = mintToken(ApiTokenScope.READ)
        assertThat(call(token, "get_week_plan", "week" to "current")["structuredContent"]["weekStart"].asString()).isNotBlank()

        listOf(
            call(token, "submit_week_plan", "week" to "current", "tasks" to emptyList<Any>()),
            call(token, "cancel_event", "eventId" to UUID.randomUUID().toString()),
        ).forEach { assertThat(it["content"][0]["text"].asString()).contains("scope: plan") }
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
    fun `a value that can't be stored as sent is refused on either protocol, not altered or a server fault`() {
        val token = mintToken(ApiTokenScope.WRITE)
        fun create(vararg arguments: Pair<String, Any?>): List<JsonNode> {
            val params = mapOf("name" to "create_task", "arguments" to mapOf("title" to "x", *arguments))
            return listOf(
                result(legacy(token, "tools/call", params)),
                result(modern(token, "tools/call", params, name = "create_task")),
            )
        }

        listOf(
            "estimatedMinutes" to -5,
            "estimatedMinutes" to 1.5,
            "deadline" to "2027-02-30",
        ).forEach { (field, value) ->
            assertThat(create(field to value)).allSatisfy { refused ->
                assertThat(refused["isError"].asBoolean()).isTrue()
                assertThat(refused["content"][0]["text"].asString()).contains(field)
            }
        }
        assertThat(create("estimatedMinutes" to 30.0)).allSatisfy { created ->
            assertThat(created["structuredContent"]["estimatedMinutes"].asInt()).isEqualTo(30)
        }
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

    // --- AI access: the user's own setting, and that of the people they share a board with ---

    private fun call(token: String, tool: String, vararg arguments: Pair<String, Any?>): JsonNode =
        result(legacy(token, "tools/call", mapOf("name" to tool, "arguments" to mapOf(*arguments))))

    private fun setAiAccess(userId: UUID, enabled: Boolean) {
        jdbcTemplate.update("UPDATE user_settings SET external_ai_enabled = ? WHERE user_id = ?", enabled, userId)
    }

    @Test
    fun `no tool runs while the user's own AI access is off, on either protocol`() {
        val token = mintToken(ApiTokenScope.PLAN)
        setAiAccess(DEV_USER_ID, false)
        try {
            val outcomes = listOf(
                call(token, "get_profile"),
                call(token, "search_tasks", "includeHidden" to true),
                call(token, "create_task", "title" to "Not created"),
                call(token, "get_week_plan", "week" to "current"),
                result(modern(token, "tools/call", mapOf("name" to "list_boards", "arguments" to emptyMap<String, Any>()), name = "list_boards")),
            )
            assertThat(outcomes).allSatisfy {
                assertThat(it["isError"].asBoolean()).isTrue()
                assertThat(it["content"][0]["text"].asString()).contains("turned off connected assistants")
            }
        } finally {
            setAiAccess(DEV_USER_ID, true)
        }
        assertThat(call(token, "search_tasks", "q" to "Not created")["structuredContent"]["count"].asInt()).isZero()
    }

    @Test
    fun `the built-in AI's setting doesn't stop connected assistants`() {
        jdbcTemplate.update("UPDATE user_settings SET ai_enabled = false WHERE user_id = ?", DEV_USER_ID)
        try {
            assertThat(call(mintToken(ApiTokenScope.READ), "list_boards")["structuredContent"]["boards"]).isNotEmpty()
        } finally {
            jdbcTemplate.update("UPDATE user_settings SET ai_enabled = true WHERE user_id = ?", DEV_USER_ID)
        }
    }

    @Test
    fun `a board whose owner turned connected assistants off is never shown, but can be added to`() {
        val token = mintToken(ApiTokenScope.WRITE)
        val board = boardService.createBoard(DEV_USER_ID, "Shared secret board").id
        val partner = userAuthService.createUnclaimedUser().id!!
        jdbcTemplate.update(
            "INSERT INTO board_membership (id, board_id, user_id, role, joined_at) VALUES (?, ?, ?, 'MEMBER', ?)",
            UUID.randomUUID(), board, partner, Timestamp.from(Instant.now()),
        )
        val category = categoryService.getCategories(DEV_USER_ID, board).first().id
        val task = backlogTaskService.createTask(
            partner, board, CreateBacklogTaskRequest(title = "Partner's task", categoryId = category.toString()),
        )
        val taskId = "taskId" to task.id.toString()
        assertThat(call(token, "get_task", taskId)["structuredContent"]["title"].asString()).isEqualTo("Partner's task")

        // Another member's own setting is theirs alone; the board's switch is what counts.
        setAiAccess(partner, false)
        assertThat(call(token, "get_task", taskId)["structuredContent"]["title"].asString()).isEqualTo("Partner's task")
        boardService.updateBoard(DEV_USER_ID, board, UpdateBoardRequest(externalAiEnabled = false))

        assertThat(call(token, "search_tasks", "status" to listOf("all"), "includeHidden" to true).toString()).doesNotContain("Partner's")
        listOf("list_boards", "list_categories", "list_tags").forEach { tool ->
            assertThat(call(token, tool).toString()).describedAs(tool).doesNotContain(board.toString())
        }
        listOf(
            call(token, "search_tasks", "board" to board.toString()),
            call(token, "list_categories", "board" to board.toString()),
            call(token, "list_tags", "board" to board.toString()),
            call(token, "get_task", taskId, "includeHidden" to true),
            call(token, "update_task", taskId, "priority" to "high"),
            call(token, "complete_task", taskId),
            call(token, "archive_task", taskId),
        ).forEach {
            assertThat(it["isError"].asBoolean()).describedAs(it.toString()).isTrue()
            assertThat(it["content"][0]["text"].asString()).contains("owner has turned off connected assistants").doesNotContain("Partner's", "secret")
        }
        assertThat(backlogTaskService.findTask(partner, task.id)!!.version).isEqualTo(task.version)

        val added = call(token, "create_task", "title" to "Buy milk", "boardId" to board.toString())["structuredContent"]
        assertThat(added["title"].asString()).isEqualTo("Buy milk")
        assertThat(added["boardName"].asString() + added["categoryLabel"].asString()).isEmpty()
        // A board the user isn't on answers as before, not with the explanation about assistants.
        assertThat(call(token, "search_tasks", "board" to UUID.randomUUID().toString())["content"][0]["text"].asString())
            .contains("isn't a member")
    }

    private companion object {
        const val LEGACY_VERSION = "2025-11-25"
        const val MODERN_VERSION = "2026-07-28"
    }
}
