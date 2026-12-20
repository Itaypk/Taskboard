package dev.itayp.tasker.mcp

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class McpClientsTest {

    @Test
    fun `known clients are bucketed by name, anything else is other`() {
        assertThat(McpClients.bucket("claude-ai")).isEqualTo("claude")
        assertThat(McpClients.bucket("Claude Code/2.1.3")).isEqualTo("claude")
        assertThat(McpClients.bucket("openai-mcp/1.0")).isEqualTo("chatgpt")
        assertThat(McpClients.bucket("Cursor/1.2")).isEqualTo("cursor")
        assertThat(McpClients.bucket("Visual Studio Code")).isEqualTo("vscode")
        assertThat(McpClients.bucket("my-script")).isEqualTo(McpClients.OTHER)
        assertThat(McpClients.bucket(null)).isEqualTo(McpClients.OTHER)
    }
}
