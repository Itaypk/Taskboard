package dev.itayp.tasker.controller

import dev.itayp.tasker.ai.AiProperties
import dev.itayp.tasker.config.AppProperties
import dev.itayp.tasker.mcp.oauth.McpOAuthProperties
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.Link
import org.commonmark.node.Node
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.AttributeProvider
import org.commonmark.renderer.html.HtmlRenderer
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component

/**
 * The static content pages whose text the server renders into the document itself (see
 * [IndexHtmlController]), so crawlers, link-preview bots and LLM agents that don't run JavaScript get
 * the page — with its own title and canonical URL — rather than the landing page.
 *
 * The SPA shows the same rendering: it takes the body from the document on a direct load, and from
 * [ContentPageController] after client-side navigation, so the markdown (`tasker-frontend/src/auth/`,
 * copied to `content/` on the classpath by `processResources`) has this one renderer. Titles and
 * descriptions are English, like the pages.
 * `{{APP_NAME}}` in a description is filled in like in the markdown.
 */
enum class ContentPage(val path: String, val file: String, val title: String, val description: String) {
    TERMS(
        "/terms", "tos.md", "Terms of Service",
        "The terms for using {{APP_NAME}}: your data, third-party services, acceptable use, and the lack of guarantees.",
    ),
    PRIVACY(
        "/privacy", "privacy-policy.md", "Privacy Policy",
        "What data {{APP_NAME}} collects, how it is protected and used, which third parties are involved, and how to export or delete it.",
    ),
    ABOUT(
        "/about", "about.md", "About",
        "Why {{APP_NAME}} exists, who builds and runs it, and what state it's in.",
    ),
    FAQ(
        "/faq", "faq.md", "Frequently asked questions",
        "What {{APP_NAME}} is, how it works, how your data is handled, and what it costs.",
    ),
    ASSISTANTS(
        "/assistants", "assistants.md", "Connect your AI assistant",
        "How to use {{APP_NAME}} from Claude, ChatGPT and other assistants: setup, access levels, example prompts and troubleshooting.",
    ),
    WHATS_NEW(
        "/whats-new", "whats-new.md", "What's new",
        "The latest features and improvements in {{APP_NAME}}.",
    ),
    ;

    /** The page's name in [ContentPageController]'s URL: its path without the leading slash. */
    val slug: String get() = path.removePrefix("/")

    companion object {
        fun forPath(path: String): ContentPage? = entries.firstOrNull { it.path == path }

        fun forSlug(slug: String): ContentPage? = entries.firstOrNull { it.slug == slug }
    }
}

/**
 * The content pages this instance serves: all of them but those the operator hid with
 * `TASKER_HIDDEN_PAGES`. A hidden page answers 404 everywhere ([IndexHtmlController],
 * [ContentPageController]) and the SPA leaves it out of its routes and footer (`contentPages` in the
 * public config). Links to it from the other pages are rendered as plain text ([ContentPageRenderer]).
 */
@Component
class ContentPages(appProperties: AppProperties) {

    // Initialized here rather than in `init`: kotlin-spring opens @Component classes and their properties.
    val shown: List<ContentPage> = shownPages(appProperties.hiddenPages)

    fun isShown(page: ContentPage): Boolean = page in shown

    private companion object {
        fun shownPages(hiddenPages: List<String>): List<ContentPage> {
            val hidden = hiddenPages.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
            val known = ContentPage.entries.map { it.slug }
            val unknown = hidden - known.toSet()
            require(unknown.isEmpty()) { "TASKER_HIDDEN_PAGES: unknown pages $unknown; the pages are ${known.joinToString()}" }
            return ContentPage.entries.filter { it.slug !in hidden }
        }
    }
}

/** The privacy policy's sentence about AI data retention, present only while it's true. */
const val AI_RETENTION_NOTE =
    "Requests to AI providers are only routed to endpoints with a zero-data-retention policy: the " +
        "provider doesn't store your input or its response once the request completes. The one " +
        "exception is input flagged by automated abuse screening (OpenRouter's or the provider's): " +
        "it may be kept for a limited time, up to 90 days at some providers, to review it, and " +
        "reported where the law requires. It is never used to train models."

/** Renders a [ContentPage]'s markdown to HTML, with this instance's name, contact addresses and settings filled in. */
@Component
class ContentPageRenderer(
    private val appProperties: AppProperties,
    private val aiProperties: AiProperties,
    private val mcpOAuthProperties: McpOAuthProperties,
    contentPages: ContentPages,
) {

    private val hiddenPaths: Set<String> = ContentPage.entries.filterNot(contentPages::isShown).map { it.path }.toSet()

    private val parser = Parser.builder().build()

    // The markdown is our own, but there's no reason to let raw HTML through.
    private val renderer = HtmlRenderer.builder()
        .escapeHtml(true)
        .attributeProviderFactory { AttributeProvider { node, _, attributes -> openLinksElsewhere(node, attributes) } }
        .build()

    /** Every page's body, rendered once: the markdown and the settings it depends on are fixed for the process. */
    private val bodies: Map<ContentPage, String> by lazy {
        ContentPage.entries.mapNotNull { page -> renderBody(page)?.let { page to it } }.toMap()
    }

    /** The page body as HTML, or null when the markdown isn't on the classpath. */
    fun body(page: ContentPage): String? = bodies[page]

    /** Renders afresh; [body] is the cached form. */
    fun renderBody(page: ContentPage): String? =
        document(page)?.let { renderer.render(it.also(::unlinkHiddenPages)) }

    /** The page as this instance shows it: parsed, with its conditional sections and placeholders resolved. */
    fun document(page: ContentPage): Node? =
        readMarkdown(page)?.let { parser.parse(fillPlaceholders(resolveSections(it))) }

    /**
     * Keeps or drops the parts of a page that apply only to some instances: `{{#NAME}}` … `{{/NAME}}`,
     * each marker on a line of its own. Sections can be nested. An unknown name fails, so a typo can't publish or hide text.
     */
    fun resolveSections(markdown: String): String =
        SECTION.replace(markdown) { match ->
            val (name, content) = match.destructured
            if (isSectionShown(name)) resolveSections(content) else ""
        }

    private fun isSectionShown(name: String): Boolean = when (name) {
        "MCP_OAUTH" -> mcpOAuthProperties.enabled
        "CLAUDE_DIRECTORY" -> mcpOAuthProperties.listedInClaudeDirectory
        else -> error("Unknown section {{#$name}} in a content page")
    }

    /** A link to a page this instance doesn't serve would be a 404: keep its text, drop the link. */
    private fun unlinkHiddenPages(document: Node) {
        if (hiddenPaths.isEmpty()) return
        document.accept(object : AbstractVisitor() {
            override fun visit(link: Link) {
                if (link.destination !in hiddenPaths) return visitChildren(link)
                var child = link.firstChild
                while (child != null) {
                    val next = child.next
                    link.insertBefore(child)
                    child = next
                }
                link.unlink()
            }
        })
    }

    fun fillPlaceholders(text: String): String =
        text.replace("{{APP_NAME}}", appProperties.name)
            .replace("{{APP_URL}}", appProperties.baseUrl)
            .replace("{{SUPPORT_EMAIL}}", appProperties.supportEmail)
            .replace("{{ABUSE_EMAIL}}", appProperties.abuseEmail)
            .replace("{{CLAUDE_DIRECTORY_URL}}", mcpOAuthProperties.claudeDirectoryUrl)
            .replace("{{AI_RETENTION_NOTE}}", if (aiProperties.zeroDataRetentionInEffect) AI_RETENTION_NOTE else "")

    /**
     * A link out of the app opens in a new tab, like links in task notes (the SPA's `MarkdownRenderer`).
     * Root-relative links (`/privacy`) are our own pages and stay in the tab, as do `mailto:` links.
     */
    private fun openLinksElsewhere(node: Node, attributes: MutableMap<String, String>) {
        val href = (node as? Link)?.destination ?: return
        val internal = href.startsWith("/") && !href.startsWith("//")
        if (internal || href.startsWith("mailto:")) return
        attributes["target"] = "_blank"
        attributes["rel"] = "noopener noreferrer"
    }

    private fun readMarkdown(page: ContentPage): String? =
        ClassPathResource("content/${page.file}").takeIf { it.exists() }
            ?.inputStream?.use { it.readBytes().toString(Charsets.UTF_8) }

    private companion object {
        val SECTION = Regex("(?ms)^\\{\\{#(\\w+)}}\\n(.*?)^\\{\\{/\\1}}\\n")
    }
}
