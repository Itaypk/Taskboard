package dev.itayp.tasker.mcp

import dev.itayp.tasker.security.TaskerPrincipal
import io.modelcontextprotocol.common.McpTransportContext
import io.modelcontextprotocol.server.McpTransportContextExtractor
import jakarta.servlet.http.HttpServletRequest
import org.springframework.security.core.context.SecurityContextHolder

/**
 * Captures the caller into the SDK's transport context on the request thread, where the security
 * filter chain left the token's principal. Tool handlers read it from there, never from
 * `SecurityContextHolder`, because the SDK may run them on another thread.
 */
object McpCallerExtractor : McpTransportContextExtractor<HttpServletRequest> {

    const val CALLER_KEY = "backlog.caller"

    override fun extract(request: HttpServletRequest): McpTransportContext {
        val authentication = SecurityContextHolder.getContext().authentication
        val principal = authentication?.principal as? TaskerPrincipal ?: return McpTransportContext.EMPTY
        val caller = McpCaller(
            userId = principal.userId,
            authorities = authentication.authorities.mapNotNullTo(mutableSetOf()) { it.authority },
            client = McpClients.bucket(request.getHeader("User-Agent")),
        )
        return McpTransportContext.create(mapOf(CALLER_KEY to caller))
    }

    fun caller(context: McpTransportContext?): McpCaller? = context?.get(CALLER_KEY) as? McpCaller
}

/**
 * Client names bucketed to a short, fixed list, so the metric's `client` label stays bounded
 * whatever a client sends. Matched on the MCP client name where the protocol carries it (2026-07-28
 * sends it on every request), and on the User-Agent otherwise.
 */
object McpClients {

    private val KNOWN = listOf(
        "claude" to "claude",
        "anthropic" to "claude",
        "chatgpt" to "chatgpt",
        "openai" to "chatgpt",
        "cursor" to "cursor",
        "vscode" to "vscode",
        "visual studio code" to "vscode",
        "copilot" to "vscode",
        "gemini" to "gemini",
        "goose" to "goose",
    )

    const val OTHER = "other"

    /** Every value [bucket] can return. */
    val BUCKETS: List<String> = (KNOWN.map { it.second } + OTHER).distinct()

    fun bucket(raw: String?): String {
        val name = raw?.lowercase() ?: return OTHER
        return KNOWN.firstOrNull { (needle, _) -> needle in name }?.second ?: OTHER
    }
}
