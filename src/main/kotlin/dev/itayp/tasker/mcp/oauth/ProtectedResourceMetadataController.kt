package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.config.AppProperties
import dev.itayp.tasker.jpa.ApiTokenScope
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/**
 * OAuth protected resource metadata (RFC 9728) for the MCP endpoint: how a client finds the
 * authorization server. Served at the path form for a resource at `/mcp`, which the `401`'s
 * `resource_metadata` points at, and at the bare well-known path for clients that probe the origin.
 *
 * `resource` must equal the URL the user enters (Claude and ChatGPT compare it exactly), and
 * `authorization_servers` has exactly one entry, since Claude uses only the first. Exists only
 * while MCP OAuth is on: metadata without a working server behind it starts flows that fail.
 */
@RestController
@ConditionalOnBooleanProperty("tasker.mcp.oauth.enabled")
class ProtectedResourceMetadataController(
    private val appProperties: AppProperties,
) {

    @GetMapping(path = [MCP_METADATA_PATH, BARE_METADATA_PATH], produces = [MediaType.APPLICATION_JSON_VALUE])
    fun metadata(): Map<String, Any> {
        val base = appProperties.baseUrl.trimEnd('/')
        return linkedMapOf(
            "resource" to base + McpOAuthConfiguration.MCP_PATH,
            "authorization_servers" to listOf(base),
            "scopes_supported" to listOf(ApiTokenScope.READ, ApiTokenScope.WRITE, ApiTokenScope.PLAN),
            "bearer_methods_supported" to listOf("header"),
            "resource_name" to appProperties.name,
        )
    }

    companion object {
        const val MCP_METADATA_PATH = "/.well-known/oauth-protected-resource/mcp"
        const val BARE_METADATA_PATH = "/.well-known/oauth-protected-resource"
    }
}
