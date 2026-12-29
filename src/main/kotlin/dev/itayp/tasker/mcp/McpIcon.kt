package dev.itayp.tasker.mcp

/**
 * The server's icon as MCP clients and registries show it, in the Server Card and in `serverInfo`.
 * `server.json` lists the hosted instance's (kept equal by `DiscoveryIntegrationTest`).
 */
data class McpIcon(val src: String, val mimeType: String, val sizes: List<String>) {

    companion object {
        /** The web app's own icons (`tasker-frontend/public`), largest last. */
        private val SIZES = listOf("48x48" to "favicon-48x48.png", "192x192" to "icon-192x192.png", "512x512" to "icon-512x512.png")

        fun all(baseUrl: String): List<McpIcon> =
            SIZES.map { (size, file) -> McpIcon("$baseUrl/$file", "image/png", listOf(size)) }
    }
}
