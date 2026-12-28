package dev.itayp.tasker.controller

import dev.itayp.tasker.ai.AiProperties
import dev.itayp.tasker.ai.OpenRouterAiProperties
import dev.itayp.tasker.config.AppProperties
import dev.itayp.tasker.mcp.oauth.McpOAuthProperties
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class ContentPageRendererTest {

    private val appProperties = AppProperties(
        baseUrl = "https://tasks.acme.test",
        name = "Acme Tasks",
        supportEmail = "help@acme.test",
        abuseEmail = "abuse@acme.test",
    )

    private val renderer = ContentPageRenderer(appProperties, AiProperties(apiKey = "key", openrouter = OpenRouterAiProperties(zeroDataRetention = true)), McpOAuthProperties(), ContentPages(appProperties))

    @Test
    fun `fills in the instance's name, URL and contact addresses`() {
        assertThat(renderer.fillPlaceholders("{{APP_NAME}} at {{APP_URL}}: {{SUPPORT_EMAIL}}, {{ABUSE_EMAIL}}"))
            .isEqualTo("Acme Tasks at https://tasks.acme.test: help@acme.test, abuse@acme.test")
    }

    @ParameterizedTest
    @EnumSource(ContentPage::class)
    fun `renders every page's markdown with no placeholder left`(page: ContentPage) {
        val body = renderer.renderBody(page)

        assertThat(body).isNotNull().contains("<h2>", "Acme Tasks").doesNotContain("{{", "Backlog.fyi")
        assertThat(renderer.fillPlaceholders(page.description)).contains("Acme Tasks").doesNotContain("{{")
    }

    @Test
    fun `the privacy policy promises zero data retention only while it is enforced`() {
        assertThat(renderer.renderBody(ContentPage.PRIVACY)).contains(AI_RETENTION_NOTE)

        val withoutZdr = ContentPageRenderer(appProperties, AiProperties(apiKey = "key", openrouter = OpenRouterAiProperties(zeroDataRetention = false)), McpOAuthProperties(), ContentPages(appProperties))
        val withoutAi = ContentPageRenderer(appProperties, AiProperties(apiKey = "", openrouter = OpenRouterAiProperties(zeroDataRetention = true)), McpOAuthProperties(), ContentPages(appProperties))
        assertThat(withoutZdr.renderBody(ContentPage.PRIVACY)).doesNotContain("zero-data-retention", "{{")
        assertThat(withoutAi.renderBody(ContentPage.PRIVACY)).doesNotContain("zero-data-retention", "{{")
    }

    @Test
    fun `a conditional section is shown only while its feature is on`() {
        val markdown = "before\n\n{{#MCP_OAUTH}}\n### Sign in\n\n{{/MCP_OAUTH}}\nafter\n"
        val withOAuth = ContentPageRenderer(appProperties, AiProperties(apiKey = ""), McpOAuthProperties(enabled = true), ContentPages(appProperties))

        assertThat(withOAuth.resolveSections(markdown)).isEqualTo("before\n\n### Sign in\n\nafter\n")
        assertThat(renderer.resolveSections(markdown)).isEqualTo("before\n\nafter\n")
    }

    @Test
    fun `the assistant guide offers sign-in only while it's on, and tokens always`() {
        val withOAuth = ContentPageRenderer(appProperties, AiProperties(apiKey = ""), McpOAuthProperties(enabled = true), ContentPages(appProperties))

        assertThat(withOAuth.renderBody(ContentPage.ASSISTANTS)).contains("<h2>Connect Claude</h2>", "Connect with a token", "https://tasks.acme.test/mcp")
        assertThat(renderer.renderBody(ContentPage.ASSISTANTS)).doesNotContain("<h2>Connect Claude</h2>").contains("Connect with a token")
    }

    @Test
    fun `Claude's directory is linked only by an instance listed there, with sign-in on`() {
        val url = "https://claude.ai/directory/connectors/acme"
        fun render(page: ContentPage, enabled: Boolean, directoryUrl: String) = ContentPageRenderer(
            appProperties, AiProperties(apiKey = ""), McpOAuthProperties(enabled = enabled, claudeDirectoryUrl = directoryUrl), ContentPages(appProperties),
        ).renderBody(page)

        for (page in listOf(ContentPage.ASSISTANTS, ContentPage.WHATS_NEW)) {
            assertThat(render(page, enabled = true, directoryUrl = url)).contains("href=\"$url\"").doesNotContain("{{")
            assertThat(render(page, enabled = true, directoryUrl = "")).doesNotContain("Claude's directory", "{{")
            assertThat(render(page, enabled = false, directoryUrl = url)).doesNotContain(url, "{{")
        }
    }

    @Test
    fun `an unknown section name is refused`() {
        assertThatThrownBy { renderer.resolveSections("{{#TYPO}}\ntext\n{{/TYPO}}\n") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("TYPO")
    }

    @Test
    fun `links out of the app open in a new tab, our own pages and mail links don't`() {
        assertThat(renderer.renderBody(ContentPage.ABOUT)).contains(
            """<a href="https://github.com/Itaypk/Taskboard" target="_blank" rel="noopener noreferrer">""",
            """<a href="/privacy">""",
            """<a href="mailto:help@acme.test">""",
        )
    }

    @Test
    fun `the cached body is the rendered body`() {
        ContentPage.entries.forEach { assertThat(renderer.body(it)).isEqualTo(renderer.renderBody(it)) }
    }

    @Test
    fun `a link to a hidden page keeps its text but not the link`() {
        val hiding = AppProperties(hiddenPages = listOf("privacy"))
        val about = ContentPageRenderer(hiding, AiProperties(apiKey = ""), McpOAuthProperties(), ContentPages(hiding)).renderBody(ContentPage.ABOUT)

        assertThat(about).contains("the Privacy Policy for the details", """<a href="/terms">""")
            .doesNotContain("""href="/privacy"""")
    }

    @Test
    fun `hidden pages are matched by name, ignoring case and spaces`() {
        val pages = ContentPages(AppProperties(hiddenPages = listOf(" About", "FAQ ", "")))
        assertThat(pages.shown).containsExactly(ContentPage.TERMS, ContentPage.PRIVACY, ContentPage.ASSISTANTS, ContentPage.WHATS_NEW)
        assertThat(ContentPages(appProperties).shown).containsExactlyElementsOf(ContentPage.entries)
    }

    @Test
    fun `an unknown page name stops startup`() {
        assertThatThrownBy { ContentPages(AppProperties(hiddenPages = listOf("faq", "blog"))) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("blog")
    }

    @Test
    fun `every page path is unique and resolves back to its page`() {
        ContentPage.entries.forEach { assertThat(ContentPage.forPath(it.path)).isEqualTo(it) }
        ContentPage.entries.forEach { assertThat(ContentPage.forSlug(it.slug)).isEqualTo(it) }
        assertThat(ContentPage.forPath("/settings")).isNull()
        assertThat(ContentPage.forSlug("settings")).isNull()
    }
}
