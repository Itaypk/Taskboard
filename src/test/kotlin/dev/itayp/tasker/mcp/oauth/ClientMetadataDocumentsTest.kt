package dev.itayp.tasker.mcp.oauth

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.itayp.tasker.net.GuardedHttpClient
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import tools.jackson.databind.json.JsonMapper
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Duration
import kotlin.test.assertFailsWith

class ClientMetadataDocumentsTest {

    private lateinit var server: HttpServer
    private val loopback = InetAddress.getByName("127.0.0.1")

    private val documents = ClientMetadataDocuments(
        GuardedHttpClient("test", ClientMetadataDocuments.LIMITS, addressAllowed = { it == loopback }, requireHttps = false),
        JsonMapper.builder().build(),
        requireHttps = false,
    )

    private val clientId get() = "http://127.0.0.1:${server.address.port}/oauth/client.json"

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress(loopback, 0), 0)
        server.start()
    }

    @AfterEach
    fun stop() = server.stop(0)

    private fun serve(status: Int, body: String, headers: Map<String, String> = emptyMap()) {
        server.createContext("/oauth/client.json") { exchange: HttpExchange ->
            exchange.use {
                headers.forEach { (k, v) -> it.responseHeaders.add(k, v) }
                val bytes = body.toByteArray()
                it.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                if (bytes.isNotEmpty()) it.responseBody.write(bytes)
            }
        }
    }

    private fun document(extra: String = "", id: String = clientId) =
        """{"client_id":"$id","client_name":"Claude Code","redirect_uris":["http://localhost/callback","http://127.0.0.1/callback"]$extra}"""

    private fun failure() = assertFailsWith<ClientMetadataDocuments.Failure> { documents.fetch(clientId) }

    @Test
    fun `reads a valid document and its cache lifetime`() {
        serve(200, document(""","token_endpoint_auth_method":"none","grant_types":["authorization_code","refresh_token"]"""), mapOf("Cache-Control" to "public, max-age=3600"))

        val document = documents.fetch(clientId)

        assertThat(document.clientName).isEqualTo("Claude Code")
        assertThat(document.redirectUris).containsExactly("http://localhost/callback", "http://127.0.0.1/callback")
        assertThat(document.maxAge).isEqualTo(Duration.ofHours(1))
    }

    @Test
    fun `accepts a client that prefers another auth method but supports none, as ChatGPT's document does`() {
        serve(
            200,
            document(
                ""","token_endpoint_auth_method":"private_key_jwt","token_endpoint_auth_methods_supported":["none","private_key_jwt"],""" +
                    """"grant_types":["authorization_code","refresh_token","urn:ietf:params:oauth:grant-type:jwt-bearer"],""" +
                    """"jwks_uri":"https://client.example/oauth/jwks.json"""",
            ),
        )

        assertThat(documents.fetch(clientId).clientName).isEqualTo("Claude Code")
    }

    @Test
    fun `refuses a document naming another client_id, compared without normalization`() {
        serve(200, document(id = "$clientId/"))
        assertThat(failure().transient).isFalse()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            ""","client_secret":"s"""",
            ""","token_endpoint_auth_method":"client_secret_basic"""",
            ""","token_endpoint_auth_methods_supported":["private_key_jwt"]""",
            ""","grant_types":["client_credentials"]""",
            ""","response_types":["token"]""",
        ],
    )
    fun `refuses documents for clients we don't serve`(extra: String) {
        serve(200, document(extra))
        assertThat(failure().transient).isFalse()
    }

    @Test
    fun `refuses a document without acceptable redirect URIs`() {
        serve(200, """{"client_id":"$clientId","redirect_uris":["http://evil.example/callback"]}""")
        assertThat(failure().reason).contains("localhost")
    }

    @Test
    fun `does not follow redirects`() {
        serve(302, "", mapOf("Location" to "/elsewhere.json"))
        assertThat(failure().transient).isFalse()
    }

    @Test
    fun `server errors are transient, client errors are not`() {
        serve(503, "")
        assertThat(failure().transient).isTrue()
        server.removeContext("/oauth/client.json")
        serve(404, "")
        assertThat(failure().transient).isFalse()
    }

    @Test
    fun `refuses a document over 5 KB`() {
        serve(200, document(""","logo_uri":"${"x".repeat(6000)}""""))
        assertThat(failure().reason).contains("TOO_LARGE")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "http://client.example/client.json", "https://client.example", "https://client.example/",
            "https://user@client.example/client.json", "https://client.example/a/../client.json",
            "https://client.example/client.json#x", "not a url",
        ],
    )
    fun `client_id URLs must follow the draft`(clientId: String) {
        assertThat(ClientMetadataDocuments.identifierProblem(clientId)).isNotNull()
    }

    @Test
    fun `a typical client_id URL is fine`() {
        assertThat(ClientMetadataDocuments.identifierProblem("https://claude.ai/oauth/claude-code-client-metadata")).isNull()
    }

    @Test
    fun `reads max-age, and treats no-store as zero`() {
        assertThat(ClientMetadataDocuments.maxAge(listOf("public, max-age=600"))).isEqualTo(Duration.ofMinutes(10))
        assertThat(ClientMetadataDocuments.maxAge(listOf("no-store"))).isEqualTo(Duration.ZERO)
        assertThat(ClientMetadataDocuments.maxAge(emptyList())).isNull()
    }
}
