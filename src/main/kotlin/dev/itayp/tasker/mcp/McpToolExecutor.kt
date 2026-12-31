package dev.itayp.tasker.mcp

import dev.itayp.tasker.ai.access.AiAccessService
import dev.itayp.tasker.ai.access.ReadableBoards
import dev.itayp.tasker.external.ExternalApiProblem
import dev.itayp.tasker.external.StaleTaskVersionException
import dev.itayp.tasker.interceptor.MdcUserInterceptor
import dev.itayp.tasker.limits.UsageLimitException
import dev.itayp.tasker.service.BoardAccessDeniedException
import dev.itayp.tasker.service.InvalidRecurrenceException
import dev.itayp.tasker.service.InvalidTaskUrlException
import dev.itayp.tasker.service.TaskEditConflictException
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import jakarta.annotation.PostConstruct
import jakarta.validation.Validator
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.stereotype.Component
import tools.jackson.databind.json.JsonMapper

/** What a tool call produced, before it is put into either protocol generation's result type. */
data class McpToolOutcome(val structured: Any?, val text: String, val isError: Boolean)

/**
 * Runs a tool for a caller: checks the token's scope, binds the arguments, calls the handler, and
 * turns every refusal into a tool error (`isError: true`) whose text is the same model-readable
 * detail the REST API sends. A tool error, unlike a JSON-RPC error, reaches the model, so it can
 * correct itself.
 *
 * The user's setting for connected assistants governs this, not the one for the app's own AI: with it
 * off no tool runs, and a board where another member turned it off is never shown ([ReadableBoards]). The
 * AI tier doesn't apply, since the assistant brings its own model.
 *
 * Counts each call as `tasker.mcp.calls{tool, outcome, client}`: whether assistants use this at all,
 * and which ones, is what decides whether the OAuth server (#379) is worth building. Every
 * combination that can happen is registered at zero on startup, as in `LoginMetrics`: a counter
 * created by its first call starts at 1, and `increase()` can't see a rise from a sample that
 * doesn't exist, so at this traffic most calls would never show.
 */
@Component
class McpToolExecutor(
    tools: BacklogMcpTools,
    private val jsonMapper: JsonMapper,
    private val validator: Validator,
    private val meterRegistry: MeterRegistry,
    private val aiAccessService: AiAccessService,
) {

    private val byName: Map<String, McpTool> = tools.all.associateBy { it.name }

    /** The tools this caller's scope allows, in declaration order. */
    fun visibleTools(caller: McpCaller?): List<McpTool> =
        if (caller == null) emptyList() else byName.values.filter { caller.mayUse(it) }

    val allTools: Collection<McpTool> get() = byName.values

    @PostConstruct
    fun bindMetrics() {
        // A read tool is never denied: every token carries at least the read scope.
        for (tool in byName.values) {
            val outcomes = if (tool.scope == McpToolScope.READ) OUTCOMES - DENIED else OUTCOMES
            for (client in McpClients.BUCKETS) outcomes.forEach { counter(tool, client, it) }
        }
    }

    /**
     * The fix differs by credential: an API token can't be widened, so the user makes a new one; a
     * connected app's access level was picked at consent, so the user connects it again.
     */
    private fun scopeRefusal(caller: McpCaller, tool: McpTool): String =
        if (caller.connectedApp) {
            "This connection's access level does not allow ${tool.name}. It needs: ${tool.scope.label}. " +
                "Ask the user to disconnect this app under Settings → Connections → Connected apps, then connect it again, " +
                "choosing an access level that includes ${tool.scope.label}."
        } else {
            "This token's scope does not allow ${tool.name}. It needs a token with scope: ${tool.scope.label}. " +
                "Ask the user to create one in Settings → Connections."
        }

    fun call(caller: McpCaller?, toolName: String, arguments: Map<String, Any?>?): McpToolOutcome {
        val tool = byName[toolName] ?: return error("Unknown tool '$toolName'.")
        // The filter chain only lets an authenticated token through, so this is a wiring fault.
        if (caller == null) return error("Not authenticated.")
        if (!caller.mayUse(tool)) {
            record(tool, caller, DENIED)
            return error(scopeRefusal(caller, tool))
        }

        if (!aiAccessService.isExternalAiEnabledForUser(caller.userId)) {
            record(tool, caller, "ai_off")
            return error(
                "The user has turned off connected assistants for their account, so you can't use it. " +
                    "They can turn it on in Settings → AI assistant; nothing works until then.",
            )
        }

        MDC.put(MdcUserInterceptor.USER_KEY, caller.userId.toString())
        try {
            val readable = ReadableBoards.only(aiAccessService.externalAiAllowedBoardIds(caller.userId))
            val result = tool.handler(caller.copy(readable = readable), McpArguments(arguments.orEmpty(), jsonMapper, validator))
            record(tool, caller, "ok")
            // Through our own mapper, so structured content reads exactly like the REST API's JSON.
            val structured = jsonMapper.convertValue(result, Map::class.java)
            return McpToolOutcome(structured = structured, text = jsonMapper.writeValueAsString(structured), isError = false)
        } catch (e: RuntimeException) {
            val detail = detailFor(e) ?: run {
                logger.error("MCP tool {} failed", toolName, e)
                record(tool, caller, "failure")
                return error("Something went wrong on the server. Nothing you sent caused it; try again later.")
            }
            logger.debug("MCP tool {} refused: {}", toolName, e.javaClass.simpleName)
            record(tool, caller, "refused")
            return error(detail)
        } finally {
            MDC.remove(MdcUserInterceptor.USER_KEY)
        }
    }

    /** The model-readable reason for an expected refusal, or null for a fault. */
    private fun detailFor(e: RuntimeException): String? = when (e) {
        is StaleTaskVersionException ->
            "${e.detail} Get the task again, check whether your change still applies, and retry with its " +
                "current version as expectedVersion."
        is ExternalApiProblem -> e.detail
        is BoardAccessDeniedException -> "That board doesn't exist or the user isn't a member of it. list_boards shows the boards."
        is UsageLimitException -> "${e.message}. Delete or archive some first; retrying won't help. Tell the user."
        is InvalidRecurrenceException -> "Invalid 'recurrence': ${e.message}"
        is InvalidTaskUrlException -> e.message
        is TaskEditConflictException, is ObjectOptimisticLockingFailureException ->
            "The task changed while this was being applied. Nothing was saved; send the same call again."
        // Services reject some values this way (an unknown status deep in a service); the message may
        // name internals, so it is not echoed, as on the REST API.
        is IllegalArgumentException -> "Some of those values are not valid. Check them against the tool's schema."
        else -> null
    }

    private fun error(detail: String) = McpToolOutcome(structured = null, text = detail, isError = true)

    private fun record(tool: McpTool, caller: McpCaller, outcome: String) =
        counter(tool, caller.client, outcome).increment()

    private fun counter(tool: McpTool, client: String, outcome: String): Counter =
        Counter.builder(METRIC)
            .description("MCP tool calls")
            .tag("tool", tool.name)
            .tag("outcome", outcome)
            .tag("client", client)
            .register(meterRegistry)

    companion object {
        const val METRIC = "tasker.mcp.calls"
        private const val DENIED = "denied"
        private val OUTCOMES = listOf("ok", "refused", DENIED, "ai_off", "failure")
        private val logger = LoggerFactory.getLogger(McpToolExecutor::class.java)
    }
}
