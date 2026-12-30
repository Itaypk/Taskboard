package dev.itayp.tasker.mcp

import dev.itayp.tasker.ai.access.ReadableBoards
import dev.itayp.tasker.security.ApiTokenAuthenticationFilter
import java.util.UUID

/**
 * Who is calling, captured from the security context on the request thread (the SDK may run tool
 * handlers elsewhere, where `SecurityContextHolder` is empty). [authorities] are the token's
 * `EXTERNAL_*` authorities; [client] is the bucketed client name for metrics.
 * [readable] is filled in by [McpToolExecutor] for each call; until then, nothing is.
 */
data class McpCaller(
    val userId: UUID,
    val authorities: Set<String>,
    val client: String,
    val readable: ReadableBoards = ReadableBoards.NONE,
) {
    fun mayUse(tool: McpTool): Boolean = tool.scope.authority in authorities

    /** Signed in through OAuth (a connected app) rather than with an API token. */
    val connectedApp: Boolean get() = ApiTokenAuthenticationFilter.CONNECTED_APP in authorities
}

/** The token scope a tool needs, each including the one before, as on the REST API. */
enum class McpToolScope(val authority: String, val label: String) {
    READ(ApiTokenAuthenticationFilter.EXTERNAL_READ, "read"),
    WRITE(ApiTokenAuthenticationFilter.EXTERNAL_WRITE, "write"),
    PLAN(ApiTokenAuthenticationFilter.EXTERNAL_PLAN, "plan"),
}

/**
 * One tool, independent of the SDK's two protocol generations: [McpServerConfiguration] turns it
 * into each one's own type. [handler] takes the parsed arguments and returns a DTO (rendered as
 * JSON), or throws; [McpToolExecutor] turns exceptions into tool errors.
 *
 * The hints follow the directories' review rules (#378): every tool states each hint explicitly, and
 * any write that modifies data is destructive, reversible or not. [idempotent] means a repeat of
 * the same call (a client retry) changes nothing more, so `update_task` isn't: each write bumps the
 * task's version.
 */
data class McpTool(
    val name: String,
    val title: String,
    val description: String,
    val inputSchema: Map<String, Any>,
    /** What a successful call's `structuredContent` looks like ([McpOutputSchemas]). */
    val outputSchema: Map<String, Any>,
    val scope: McpToolScope,
    val readOnly: Boolean,
    val destructive: Boolean,
    val idempotent: Boolean,
    val openWorld: Boolean,
    val handler: (McpCaller, McpArguments) -> Any,
)
