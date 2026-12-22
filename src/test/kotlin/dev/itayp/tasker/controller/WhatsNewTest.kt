package dev.itayp.tasker.controller

import dev.itayp.tasker.ai.AiProperties
import dev.itayp.tasker.config.AppProperties
import dev.itayp.tasker.mcp.oauth.McpOAuthProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class WhatsNewTest {

    private fun whatsNew(hiddenPages: List<String> = emptyList(), oauth: Boolean = false): WhatsNew {
        val app = AppProperties(hiddenPages = hiddenPages)
        val pages = ContentPages(app)
        return WhatsNew(pages, ContentPageRenderer(app, AiProperties(apiKey = ""), McpOAuthProperties(enabled = oauth), pages))
    }

    @Test
    fun `an entry behind a flag counts once the feature is on`() {
        val count = whatsNew().entryCount!!

        assertThat(count).isPositive()
        assertThat(whatsNew(oauth = true).entryCount).isEqualTo(count + 1)
    }

    @Test
    fun `entries beyond the seen count are unseen`() {
        val whatsNew = whatsNew()
        val count = whatsNew.entryCount!!

        assertThat(whatsNew.hasUnseen(null)).isTrue()
        assertThat(whatsNew.hasUnseen(count - 1)).isTrue()
        assertThat(whatsNew.hasUnseen(count)).isFalse()
    }

    @Test
    fun `a hidden page has no news`() {
        val hidden = whatsNew(hiddenPages = listOf("whats-new"))

        assertThat(hidden.entryCount).isNull()
        assertThat(hidden.hasUnseen(null)).isFalse()
    }
}
