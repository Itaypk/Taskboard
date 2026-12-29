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
import org.springframework.test.context.ActiveProfiles
import tools.jackson.databind.json.JsonMapper
import java.io.File
import java.time.Duration
import java.time.Instant
import javax.imageio.ImageIO

/**
 * The discovery surface for the external API: `/llms.txt`, `/.well-known/api-catalog`, the
 * sitemap entries, and the contract/skill files themselves — plus `/.well-known/security.txt`. All must be reachable with **no**
 * credential of any kind — no session cookie, no bearer token.
 *
 * Every assertion checks the *body*, not just the status. `SpaErrorController` forwards unmatched
 * paths to `index.html`, so a misnamed path or a file that failed to get packaged would otherwise
 * masquerade as a page rather than an error.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("dev")
class DiscoveryIntegrationTest(
    @Autowired val rest: TestRestTemplate,
) {
    private val mapper = JsonMapper.builder().build()

    @Test
    fun `llms_txt is served anonymously and is the real file`() {
        val response = rest.getForEntity("/llms.txt", String::class.java)

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(response.body).startsWith("# Backlog.fyi")
        // Guards against the SPA fallback quietly answering instead.
        assertThat(response.body).doesNotContain("<!doctype html")
        assertThat(response.body).contains("/external-api/SKILL.md", "/external-api/openapi.yaml")
        assertThat(response.body).contains("https://backlog.fyi/mcp", "/mcp/server-card")
    }

    @Test
    fun `api-catalog is a linkset naming the contract and the guide`() {
        val response = rest.getForEntity("/.well-known/api-catalog", String::class.java)

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        // RFC 9727 requires this exact media type; a static file could not produce it.
        assertThat(response.headers.contentType.toString()).startsWith("application/linkset+json")

        val body = response.body ?: ""
        assertThat(body).contains("\"linkset\"", "\"service-desc\"", "\"service-doc\"")
        assertThat(body).contains("/external-api/openapi.yaml", "/external-api/SKILL.md")
        assertThat(body).contains("/api/external/v1")
        assertThat(body).contains("https://backlog.fyi/mcp/server-card", "application/mcp-server-card+json")
    }

    /**
     * The links must be absolute and must follow the configured base URL — the whole reason the
     * catalogue is generated rather than a static file. In tests the default base URL applies.
     */
    @Test
    fun `api-catalog links are absolute`() {
        val body = rest.getForEntity("/.well-known/api-catalog", String::class.java).body ?: ""

        assertThat(body).contains("https://backlog.fyi/external-api/openapi.yaml")
        assertThat(body).doesNotContain("\"href\":\"/")
    }

    @Test
    fun `the MCP server card is served anonymously and matches the registry entry`() {
        val response = rest.getForEntity("/mcp/server-card", String::class.java)

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(response.headers.contentType.toString()).startsWith("application/mcp-server-card+json")
        val card = mapper.readTree(response.body)
        assertThat(card["remotes"][0]["url"].asString()).isEqualTo("https://backlog.fyi/mcp")
        assertThat(card["description"].asString().length).isLessThanOrEqualTo(100)

        // server.json is what gets published to the official registry; on the hosted instance (the
        // default base URL) the card must describe the same server. The hosted instance lets clients
        // sign in, so the remotes are compared in McpOAuthIntegrationTest, which has that switch on.
        val registry = mapper.readTree(File("server.json"))
        for (field in listOf("name", "version", "description")) {
            assertThat(card[field].asString()).`as`(field).isEqualTo(registry[field].asString())
        }
        assertThat(card["remotes"][0]["url"]).isEqualTo(registry["remotes"][0]["url"])
        assertThat(card["icons"]).isNotEmpty().isEqualTo(registry["icons"])
    }

    @Test
    fun `the MCP server card's icons exist at the size it says`() {
        val card = mapper.readTree(rest.getForEntity("/mcp/server-card", String::class.java).body)

        for (icon in card["icons"]) {
            val path = icon["src"].asString().removePrefix("https://backlog.fyi")
            val response = rest.getForEntity(path, ByteArray::class.java)
            assertThat(response.headers.contentType.toString()).`as`(path).isEqualTo(icon["mimeType"].asString())
            val image = ImageIO.read(response.body!!.inputStream())
            assertThat("${image.width}x${image.height}").`as`(path).isEqualTo(icon["sizes"][0].asString())
        }
    }

    @Test
    fun `the MCP server card is readable cross-origin and revalidates with its ETag`() {
        val headers = HttpHeaders().apply { origin = "https://some-client.example" }
        val response = rest.exchange("/mcp/server-card", HttpMethod.GET, HttpEntity<Void>(headers), String::class.java)

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(response.headers.accessControlAllowOrigin).isEqualTo("*")
        assertThat(response.headers.accessControlExposeHeaders).contains("ETag")
        val etag = response.headers.eTag
        assertThat(etag).isNotBlank()

        val again = HttpHeaders().apply { ifNoneMatch = listOf(etag!!) }
        val notModified = rest.exchange("/mcp/server-card", HttpMethod.GET, HttpEntity<Void>(again), String::class.java)
        assertThat(notModified.statusCode).isEqualTo(HttpStatus.NOT_MODIFIED)
    }

    @Test
    fun `security_txt is served anonymously with the RFC 9116 required fields`() {
        val response = rest.getForEntity("/.well-known/security.txt", String::class.java)

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        // RFC 9116 section 3: text/plain, UTF-8.
        assertThat(response.headers.contentType.toString()).startsWith("text/plain")
        val body = response.body ?: ""
        assertThat(body).doesNotContain("<!doctype html")
        assertThat(body).contains(
            "Contact: https://github.com/Itaypk/Taskboard/security/advisories/new",
            "Contact: mailto:hello@backlog.fyi",
            "Policy: https://github.com/Itaypk/Taskboard/blob/main/SECURITY.md",
            "Canonical: https://backlog.fyi/.well-known/security.txt",
        )
        val expires = Regex("^Expires: (.+)$", RegexOption.MULTILINE).find(body)?.groupValues?.get(1)
        assertThat(Instant.parse(expires)).isAfter(Instant.now()).isBefore(Instant.now().plus(Duration.ofDays(366)))
    }

    @Test
    fun `the contract and the skill are served anonymously`() {
        val spec = rest.getForEntity("/external-api/openapi.yaml", String::class.java)
        assertThat(spec.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(spec.body).contains("openapi:", "/api/external/v1/tasks")

        val skill = rest.getForEntity("/external-api/SKILL.md", String::class.java)
        assertThat(skill.statusCode).isEqualTo(HttpStatus.OK)
        assertThat(skill.body).contains("name: backlog-fyi")
    }

    @Test
    fun `sitemap advertises the contract and the skill`() {
        val response = rest.getForEntity("/sitemap.xml", String::class.java)

        assertThat(response.statusCode).isEqualTo(HttpStatus.OK)
        val body = response.body ?: ""
        assertThat(body).contains("<loc>https://backlog.fyi/external-api/SKILL.md</loc>")
        assertThat(body).contains("<loc>https://backlog.fyi/external-api/openapi.yaml</loc>")
    }

    @Test
    fun `robots points at llms_txt`() {
        val body = rest.getForEntity("/robots.txt", String::class.java).body ?: ""

        assertThat(body).contains("Sitemap: https://backlog.fyi/sitemap.xml")
        assertThat(body).contains("https://backlog.fyi/llms.txt")
    }
}
