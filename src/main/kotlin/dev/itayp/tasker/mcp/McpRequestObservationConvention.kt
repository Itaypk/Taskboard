package dev.itayp.tasker.mcp

import io.micrometer.common.KeyValue
import org.springframework.http.server.observation.DefaultServerRequestObservationConvention
import org.springframework.http.server.observation.ServerRequestObservationContext
import org.springframework.stereotype.Component

/**
 * Tags `/mcp` as its own `uri` on `http.server.requests`. The MCP SDK serves it from a plain
 * servlet ([McpServerConfiguration]), not a Spring MVC handler, so there's no matched path pattern
 * and Spring's default would tag every call there `UNKNOWN`, alongside anything else that matched
 * no handler. With this, unauthenticated probes show up as `uri="/mcp", status="401"`, and real
 * calls as their own series. `tasker.mcp.calls` still counts only tool calls that got past auth.
 *
 * Replaces Boot's default convention bean (same metric name), so everything else is tagged as before.
 */
@Component
class McpRequestObservationConvention : DefaultServerRequestObservationConvention() {
    override fun uri(context: ServerRequestObservationContext): KeyValue =
        if (context.pathPattern == null && context.carrier?.requestURI == McpServerConfiguration.ENDPOINT) {
            MCP_URI
        } else {
            super.uri(context)
        }

    private companion object {
        val MCP_URI: KeyValue = KeyValue.of("uri", McpServerConfiguration.ENDPOINT)
    }
}
