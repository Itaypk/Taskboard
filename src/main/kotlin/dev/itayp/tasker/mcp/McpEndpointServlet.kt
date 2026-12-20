package dev.itayp.tasker.mcp

import dev.itayp.tasker.ratelimit.RateLimiter
import dev.itayp.tasker.security.TaskerPrincipal
import jakarta.servlet.ServletConfig
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder

/**
 * `/mcp`: sends each request to the server for its protocol generation. A 2026-07-28 client sends
 * `Mcp-Method` on every request; older clients never do (they open with `initialize` and follow up
 * with `MCP-Protocol-Version` only), so the header alone decides.
 *
 * Also charges the request to the external API's per-user rate limit, which the MVC interceptor
 * can't do here (this servlet is outside the DispatcherServlet). One budget for REST and MCP, so a
 * token can't double it by using both.
 */
class McpEndpointServlet(
    private val modern: HttpServlet,
    private val legacy: HttpServlet,
    private val rateLimiter: RateLimiter,
) : HttpServlet() {

    /** The delegates are servlets the container never sees, so they get this one's config. */
    override fun init(config: ServletConfig) {
        super.init(config)
        modern.init(config)
        legacy.init(config)
    }

    override fun destroy() {
        modern.destroy()
        legacy.destroy()
        super.destroy()
    }

    override fun service(request: HttpServletRequest, response: HttpServletResponse) {
        val principal = SecurityContextHolder.getContext().authentication?.principal as? TaskerPrincipal
        if (principal != null && !rateLimiter.tryConsume(principal.userId.toString())) {
            response.status = TOO_MANY_REQUESTS
            response.contentType = "application/json"
            response.writer.write("""{"error":"Too many requests. Please slow down."}""")
            return
        }
        val target = if (request.getHeader(MCP_METHOD_HEADER) != null) modern else legacy
        target.service(request, response)
    }

    private companion object {
        const val MCP_METHOD_HEADER = "Mcp-Method"
        const val TOO_MANY_REQUESTS = 429
    }
}
