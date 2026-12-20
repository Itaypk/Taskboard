package dev.itayp.tasker.mcp

/**
 * The MCP server's contract version: semver over what clients see (tools, their arguments and
 * results), independent of releases. The Server Card, `server.json` and the registry carry
 * [CONTRACT]; `serverInfo` carries [forBuild], which appends the build as semver build metadata, so
 * a client report names both the contract and the exact code. Bump rules: docs/EXTERNAL-API.md,
 * "Versioning".
 */
object McpVersion {
    /** Kept equal to `server.json`'s `version` (`DiscoveryIntegrationTest`). */
    const val CONTRACT = "1.0.0"

    private val NOT_IN_BUILD_METADATA = Regex("[^0-9A-Za-z.-]")

    /**
     * `1.0.0+<build>`. The build is a commit, or a build timestamp / `dev` when there is none, so
     * characters semver doesn't allow there (the timestamp's `:`) become `-`, and empty identifiers
     * (`a..b`) are dropped.
     */
    fun forBuild(build: String): String {
        val metadata = build.replace(NOT_IN_BUILD_METADATA, "-").split('.').filter { it.isNotEmpty() }.joinToString(".")
        return if (metadata.isEmpty()) CONTRACT else "$CONTRACT+$metadata"
    }
}
