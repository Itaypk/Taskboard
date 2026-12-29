package dev.itayp.tasker.mcp

import dev.itayp.tasker.config.AppProperties
import dev.itayp.tasker.mcp.oauth.McpOAuthProperties
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.context.request.WebRequest
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.security.MessageDigest
import java.util.HexFormat

/**
 * `GET /mcp/server-card`: the MCP Server Card (SEP-2127), static metadata that lets a client or a
 * registry crawler find the server and how to connect before opening a connection. The path is the
 * extension's recommended `<streamable-http-url>/server-card`.
 *
 * Generated for the same reasons as `ApiCatalogController`: its own media type, and absolute URLs
 * that follow [AppProperties.baseUrl]. The card lists no tools on purpose (the extension leaves
 * them to `tools/list`, where they depend on the token's scope). Its name and version match the
 * official MCP Registry entry, `server.json` at the repository root, on the hosted instance.
 *
 * The `Authorization` header is required unless MCP clients can sign in (`tasker.mcp.oauth.enabled`):
 * then a client that supports MCP authorization finds its way from the `401` on `/mcp`, and the
 * header is only for API tokens. The card has no field for OAuth itself; the protected resource
 * metadata is where clients look.
 *
 * Public: it says nothing a visitor couldn't read on the home page. The open CORS policy the
 * extension asks for is in `SecurityConfiguration`; `Cache-Control` is Nginx's, like everywhere else.
 */
@RestController
class McpServerCardController(
    private val appProperties: AppProperties,
    private val jsonMapper: JsonMapper,
    private val oauthProperties: McpOAuthProperties,
) {

    @GetMapping("/mcp/server-card", produces = [SERVER_CARD_JSON])
    fun serverCard(request: WebRequest): ResponseEntity<String>? {
        val body = jsonMapper.writeValueAsString(card())
        val etag = "\"" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body.toByteArray())).take(32) + "\""
        if (request.checkNotModified(etag)) return null
        return ResponseEntity.ok().eTag(etag).body(body)
    }

    private fun card(): Map<String, Any> {
        val base = appProperties.baseUrl
        return mapOf(
            "\$schema" to SCHEMA,
            "name" to registryName(base),
            "title" to appProperties.name,
            "description" to DESCRIPTION,
            "version" to McpVersion.CONTRACT,
            "websiteUrl" to base,
            "repository" to mapOf("url" to "https://github.com/Itaypk/Taskboard", "source" to "github"),
            "icons" to McpIcon.all(base),
            "remotes" to listOf(
                mapOf(
                    "type" to "streamable-http",
                    "url" to "$base/mcp",
                    "headers" to listOf(
                        mapOf(
                            "name" to "Authorization",
                            "description" to if (oauthProperties.enabled) TOKEN_OR_SIGN_IN else TOKEN_ONLY,
                            "isRequired" to !oauthProperties.enabled,
                            "isSecret" to true,
                        ),
                    ),
                ),
            ),
        )
    }

    companion object {
        const val SERVER_CARD_JSON = "application/mcp-server-card+json"
        const val SCHEMA = "https://static.modelcontextprotocol.io/schemas/v1/server-card.schema.json"

        /** At most 100 characters (the card schema's limit). */
        const val TOKEN_ONLY = "Bearer <token>, with a token created under Settings → Connections."
        const val TOKEN_OR_SIGN_IN =
            "Bearer <token>, with a token created under Settings → Connections. Not needed by clients that sign in with MCP authorization."

        const val DESCRIPTION = "A personal task manager and AI weekly planner: search, add and update tasks, and plan the week."

        /**
         * The registry-style `namespace/name`: the base URL's host reversed, so the hosted instance is
         * `fyi.backlog/backlog`, the name its DNS record proves in the official registry.
         */
        fun registryName(baseUrl: String): String {
            val host = URI(baseUrl).host ?: "localhost"
            return host.split('.').reversed().joinToString(".") + "/" + McpServerConfiguration.SERVER_NAME
        }
    }
}
