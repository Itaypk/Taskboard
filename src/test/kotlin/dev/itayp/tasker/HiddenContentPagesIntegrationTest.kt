package dev.itayp.tasker

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.TestRestTemplate
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles

/** An operator can turn content pages off (`TASKER_HIDDEN_PAGES`); a hidden page is a 404 everywhere. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["tasker.app.hidden-pages= FAQ, privacy"],
)
@AutoConfigureTestRestTemplate
@ActiveProfiles("dev")
class HiddenContentPagesIntegrationTest(@Autowired val rest: TestRestTemplate) {

    private fun getHtml(path: String) = rest.exchange(
        path, HttpMethod.GET,
        HttpEntity<Void>(HttpHeaders().apply { accept = listOf(MediaType.TEXT_HTML) }),
        String::class.java,
    )

    @Test
    fun `a hidden page is a 404 that still renders the SPA`() {
        val response = getHtml("/faq")
        assertThat(response.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        // The plain SPA document (its landing fallback), not the FAQ's own rendering.
        assertThat(response.body).contains("""<div id="root"></div>""", "prerendered-landing")
            .doesNotContain("<title>Frequently asked questions")
    }

    @Test
    fun `the content API doesn't serve a hidden page`() {
        assertThat(rest.getForEntity("/api/public/content/privacy", String::class.java).statusCode)
            .isEqualTo(HttpStatus.NOT_FOUND)
        assertThat(rest.getForEntity("/api/public/content/terms", String::class.java).statusCode)
            .isEqualTo(HttpStatus.OK)
    }

    @Test
    fun `the SPA is told which pages exist`() {
        assertThat(getHtml("/").body).contains(""""contentPages":["terms","about","assistants","whats-new"]""")
    }

    @Test
    fun `a shown page keeps the text of a link to a hidden one, without the link`() {
        val about = getHtml("/about").body
        assertThat(about).contains("Privacy Policy", """<a href="/terms">""").doesNotContain("""href="/privacy"""")
    }
}
