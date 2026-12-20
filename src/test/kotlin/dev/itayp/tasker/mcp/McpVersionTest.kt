package dev.itayp.tasker.mcp

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class McpVersionTest {

    private val semver = Regex("""^\d+\.\d+\.\d+(\+[0-9A-Za-z-]+(\.[0-9A-Za-z-]+)*)?$""")

    @Test
    fun `a commit becomes build metadata`() {
        assertThat(McpVersion.forBuild("6cc8889b4793")).isEqualTo("${McpVersion.CONTRACT}+6cc8889b4793")
    }

    @Test
    fun `the fallbacks still make valid semver`() {
        listOf("dev", "2026-12-20T18:16:22.982Z", "a..b", "x y/z").forEach { build ->
            assertThat(McpVersion.forBuild(build)).describedAs(build).matches(semver.toPattern())
        }
    }

    @Test
    fun `nothing usable leaves the bare contract version`() {
        assertThat(McpVersion.forBuild("...")).isEqualTo(McpVersion.CONTRACT)
    }
}
