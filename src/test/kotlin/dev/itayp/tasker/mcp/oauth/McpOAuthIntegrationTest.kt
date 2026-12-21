package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.config.AppProperties
import dev.itayp.tasker.config.DEV_USER_ID
import dev.itayp.tasker.util.CapabilityTokens
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.ActiveProfiles
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/** Shared plumbing: a client, a signed-in browser, and the authorization code flow over real HTTP. */
abstract class McpOAuthFlowSupport {

    @LocalServerPort
    var port: Int = 0

    @Autowired lateinit var clients: RegisteredClientRepository
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var json: JsonMapper
    @Autowired lateinit var appProperties: AppProperties

    lateinit var clientId: String
    private lateinit var session: String

    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    val issuer get() = appProperties.baseUrl
    val resource get() = appProperties.baseUrl + "/mcp"

    val verifier = "test-verifier-" + "x".repeat(40)
    val challenge: String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

    @BeforeEach
    fun setUpClientAndSession() {
        clientId = "test-client-" + UUID.randomUUID()
        clients.save(
            RegisteredClient.withId(UUID.randomUUID().toString())
                .clientId(clientId)
                .clientName("Test client")
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("http://localhost/callback")
                .redirectUri("https://client.example/callback")
                .build(),
        )
        val login = send(HttpRequest.newBuilder(url("/api/auth/dev-login")).POST(HttpRequest.BodyPublishers.noBody()))
        session = login.headers().allValues("set-cookie").first { it.startsWith("SESSION=") }.substringBefore(';')
    }

    @AfterEach
    fun clearOAuthTables() {
        jdbc.update("DELETE FROM oauth_token")
        jdbc.update("DELETE FROM oauth_grant")
        jdbc.update("DELETE FROM oauth_client")
    }

    fun url(path: String): URI = URI.create("http://localhost:$port$path")

    fun send(request: HttpRequest.Builder): HttpResponse<String> =
        http.send(request.build(), HttpResponse.BodyHandlers.ofString())

    fun form(vararg pairs: Pair<String, String>) =
        pairs.joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, Charsets.UTF_8)}" }

    fun postForm(path: String, body: String, cookie: String? = null): HttpResponse<String> {
        val request = HttpRequest.newBuilder(url(path))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body))
        cookie?.let { request.header("Cookie", it) }
        return send(request)
    }

    fun authorize(
        redirectUri: String = "http://localhost:53682/callback",
        scope: String = "read write",
        withPkce: Boolean = true,
        resourceParam: String? = resource,
        signedIn: Boolean = true,
    ): HttpResponse<String> {
        val query = buildList {
            add("response_type" to "code")
            add("client_id" to clientId)
            add("scope" to scope)
            add("state" to "client-state")
            add("redirect_uri" to redirectUri)
            if (withPkce) {
                add("code_challenge" to challenge)
                add("code_challenge_method" to "S256")
            }
            resourceParam?.let { add("resource" to it) }
        }
        val request = HttpRequest.newBuilder(url("/oauth2/authorize?" + form(*query.toTypedArray())))
        if (signedIn) request.header("Cookie", session)
        return send(request)
    }

    /** Consents on the library's page (ours replaces it in phase 4) and returns the redirect. */
    fun consent(page: HttpResponse<String>, scopes: List<String>): HttpResponse<String> {
        assertThat(page.statusCode()).isEqualTo(200)
        val state = Regex("name=\"state\" value=\"([^\"]+)\"").find(page.body())!!.groupValues[1]
        val body = (listOf("client_id" to clientId, "state" to state) + scopes.map { "scope" to it }).toTypedArray()
        return postForm("/oauth2/authorize", form(*body), cookie = session)
    }

    fun queryParam(location: String, name: String): String? =
        Regex("[?&]$name=([^&]+)").find(location)?.groupValues?.get(1)?.let { URLDecoder.decode(it, Charsets.UTF_8) }

    fun exchange(code: String, redirectUri: String = "http://localhost:53682/callback"): HttpResponse<String> =
        postForm(
            "/oauth2/token",
            form(
                "grant_type" to "authorization_code", "code" to code, "redirect_uri" to redirectUri,
                "client_id" to clientId, "code_verifier" to verifier, "resource" to resource,
            ),
        )

    fun refresh(refreshToken: String): HttpResponse<String> =
        postForm("/oauth2/token", form("grant_type" to "refresh_token", "refresh_token" to refreshToken, "client_id" to clientId))

    fun tokens(response: HttpResponse<String>): JsonNode {
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        return json.readTree(response.body())
    }

    /** Through consent to a token response, consenting to [granted]. */
    fun connect(granted: List<String> = listOf("read")): JsonNode {
        val location = consent(authorize(), granted).headers().firstValue("location").orElseThrow()
        return tokens(exchange(queryParam(location, "code")!!))
    }

    /** `tools/list` on `/mcp`, the 2025-11-25 way (no `initialize` needed on the stateless server). */
    fun listTools(bearer: String?): HttpResponse<String> {
        val request = HttpRequest.newBuilder(url("/mcp"))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", "2025-11-25")
            .POST(HttpRequest.BodyPublishers.ofString("""{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}"""))
        bearer?.let { request.header("Authorization", "Bearer $it") }
        return send(request)
    }

    fun get(path: String, bearer: String? = null): HttpResponse<String> {
        val request = HttpRequest.newBuilder(url(path))
        bearer?.let { request.header("Authorization", "Bearer $it") }
        return send(request)
    }

    fun strings(node: JsonNode): List<String> = (0 until node.size()).map { node[it].asString() }

    fun grantRevokedAt(): Any? =
        jdbc.queryForList("SELECT revoked_at FROM oauth_grant WHERE user_id = ?", DEV_USER_ID).single()["REVOKED_AT"]
}

/**
 * The context is closed after the class: it exists only for these tests, and the test JVM's heap
 * doesn't stretch to keeping one more cached context around for the rest of the suite.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["tasker.mcp.oauth.enabled=true", "tasker.mcp.oauth.refresh-reuse-grace=2s"],
)
@ActiveProfiles("dev")
@DirtiesContext
class McpOAuthIntegrationTest : McpOAuthFlowSupport() {

    @Test
    fun `metadata states only what we support`() {
        val metadata = json.readTree(send(HttpRequest.newBuilder(url("/.well-known/oauth-authorization-server"))).body())

        assertThat(metadata["issuer"].asString()).isEqualTo(issuer)
        assertThat(strings(metadata["token_endpoint_auth_methods_supported"])).containsExactly("none")
        assertThat(strings(metadata["grant_types_supported"]))
            .containsExactly("authorization_code", "refresh_token")
        assertThat(strings(metadata["scopes_supported"])).containsExactly("read", "write", "plan")
        assertThat(strings(metadata["code_challenge_methods_supported"])).containsExactly("S256")
        assertThat(metadata["authorization_response_iss_parameter_supported"].asBoolean()).isTrue()
        assertThat(metadata.propertyNames()).doesNotContain(
            "jwks_uri", "introspection_endpoint", "device_authorization_endpoint", "dpop_signing_alg_values_supported",
            "tls_client_certificate_bound_access_tokens", "pushed_authorization_request_endpoint",
        )
    }

    @Test
    fun `a localhost client connects on any port, with the scope the user narrowed it to`() {
        val redirect = consent(authorize(scope = "read write"), listOf("read"))

        assertThat(redirect.statusCode()).isEqualTo(302)
        val location = redirect.headers().firstValue("location").orElseThrow()
        assertThat(location).startsWith("http://localhost:53682/callback?")
        assertThat(queryParam(location, "state")).isEqualTo("client-state")
        assertThat(queryParam(location, "iss")).isEqualTo(issuer)

        val response = exchange(queryParam(location, "code")!!)
        val tokens = tokens(response)
        // RFC 6749, section 5.1; nothing in front of the app adds it on these paths.
        assertThat(response.headers().firstValue("cache-control").orElse("")).contains("no-store")
        assertThat(tokens["access_token"].asString()).startsWith("blo_")
        assertThat(tokens["refresh_token"].asString()).startsWith("blr_")
        assertThat(tokens["scope"].asString()).isEqualTo("read")
    }

    @Test
    fun `only hashes are stored`() {
        val tokens = connect()
        val access = tokens["access_token"].asString()
        val refresh = tokens["refresh_token"].asString()

        val stored = jdbc.queryForList("SELECT token_hash FROM oauth_token", String::class.java)
        assertThat(stored).contains(CapabilityTokens.hash(access), CapabilityTokens.hash(refresh))
        assertThat(stored).doesNotContain(access, refresh)
        val everything = jdbc.queryForList("SELECT * FROM oauth_grant").toString() +
            jdbc.queryForList("SELECT * FROM oauth_token").toString()
        assertThat(everything).doesNotContain(access, refresh)
    }

    @Test
    fun `a refresh rotates, and a refresh repeated at once keeps both pairs working`() {
        val first = connect()["refresh_token"].asString()

        val second = tokens(refresh(first))["refresh_token"].asString()
        assertThat(second).isNotEqualTo(first)

        // Within the grace window: a client that refreshed twice gets a pair either way.
        val sibling = tokens(refresh(first))["refresh_token"].asString()
        assertThat(tokens(refresh(second))["refresh_token"].asString()).startsWith("blr_")
        assertThat(tokens(refresh(sibling))["refresh_token"].asString()).startsWith("blr_")
        assertThat(grantRevokedAt()).isNull()
    }

    @Test
    fun `a rotated-out refresh token presented again after the grace window revokes the connection`() {
        val first = connect()["refresh_token"].asString()
        val second = tokens(refresh(first))["refresh_token"].asString()
        Thread.sleep(2_100) // past the two-second grace window set for this class

        assertThat(refresh(first).body()).contains("invalid_grant")

        assertThat(refresh(second).body()).contains("invalid_grant")
        assertThat(grantRevokedAt()).isNotNull()
    }

    @Test
    fun `a code works once, and using it again revokes what it issued`() {
        val location = consent(authorize(), listOf("read")).headers().firstValue("location").orElseThrow()
        val code = queryParam(location, "code")!!
        val issued = tokens(exchange(code))

        val again = exchange(code)

        assertThat(again.statusCode()).isEqualTo(400)
        assertThat(again.body()).contains("invalid_grant")
        assertThat(refresh(issued["refresh_token"].asString()).body()).contains("invalid_grant")
        assertThat(grantRevokedAt()).isNotNull()
    }

    @Test
    fun `a public client can revoke its connection`() {
        val refreshToken = connect()["refresh_token"].asString()

        val revoked = postForm("/oauth2/revoke", form("token" to refreshToken, "client_id" to clientId))

        assertThat(revoked.statusCode()).isEqualTo(200)
        assertThat(refresh(refreshToken).body()).contains("invalid_grant")
        assertThat(grantRevokedAt()).isNotNull()
    }

    @Test
    fun `PKCE is required`() {
        val response = authorize(withPkce = false)

        val location = response.headers().firstValue("location").orElse("")
        assertThat(queryParam(location, "error")).isEqualTo("invalid_request")
        assertThat(queryParam(location, "iss")).isEqualTo(issuer)
    }

    @Test
    fun `a resource other than the MCP endpoint is refused`() {
        val response = authorize(resourceParam = "https://elsewhere.example/api")

        val location = response.headers().firstValue("location").orElse("")
        assertThat(queryParam(location, "error")).isEqualTo("invalid_target")
        assertThat(queryParam(location, "iss")).isEqualTo(issuer)
    }

    @Test
    fun `other hosts' redirect URIs must match exactly, port included`() {
        val response = authorize(redirectUri = "https://client.example:8443/callback")

        // An unregistered redirect URI gets no redirect at all.
        assertThat(response.statusCode()).isEqualTo(400)
        assertThat(response.headers().firstValue("location")).isEmpty()
    }

    // --- The resource side: /mcp ---

    @Test
    fun `protected resource metadata points at this authorization server`() {
        for (path in listOf("/.well-known/oauth-protected-resource/mcp", "/.well-known/oauth-protected-resource")) {
            val metadata = json.readTree(get(path).body())
            assertThat(metadata["resource"].asString()).isEqualTo(resource)
            assertThat(strings(metadata["authorization_servers"])).containsExactly(issuer)
            assertThat(strings(metadata["scopes_supported"])).containsExactly("read", "write", "plan")
            assertThat(strings(metadata["bearer_methods_supported"])).containsExactly("header")
        }
    }

    @Test
    fun `a 401 on mcp says where the metadata is, and that a sent token failed`() {
        val unauthenticated = listTools(null)
        assertThat(unauthenticated.statusCode()).isEqualTo(401)
        assertThat(unauthenticated.headers().firstValue("www-authenticate").orElse(""))
            .isEqualTo("Bearer resource_metadata=\"$issuer/.well-known/oauth-protected-resource/mcp\"")

        val badToken = listTools("blo_not-a-real-token")
        assertThat(badToken.statusCode()).isEqualTo(401)
        assertThat(badToken.headers().firstValue("www-authenticate").orElse("")).endsWith(", error=\"invalid_token\"")
    }

    @Test
    fun `an access token works on mcp, within its scope`() {
        val access = connect(granted = listOf("read"))["access_token"].asString()

        val response = listTools(access)

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        // A read-scoped connection sees the read tools only.
        assertThat(response.body()).contains("\"name\":\"search_tasks\"").doesNotContain("\"name\":\"create_task\"")
    }

    @Test
    fun `an access token works nowhere but mcp`() {
        val access = connect(granted = listOf("read"))["access_token"].asString()

        val external = get("/api/external/v1/tasks", access)
        assertThat(external.statusCode()).isEqualTo(401)
        // The REST API gets no sign-in challenge: OAuth can't get a token for it.
        assertThat(external.headers().firstValue("www-authenticate").orElse("")).doesNotContain("resource_metadata")
        assertThat(get("/api/v1/boards", access).statusCode()).isEqualTo(401)
    }

    @Test
    fun `a revoked connection's access token stops working at once`() {
        val tokens = connect()
        val access = tokens["access_token"].asString()
        assertThat(listTools(access).statusCode()).isEqualTo(200)

        postForm("/oauth2/revoke", form("token" to tokens["refresh_token"].asString(), "client_id" to clientId))

        assertThat(listTools(access).statusCode()).isEqualTo(401)
    }

    @Test
    fun `an access token from a refresh replaces nothing it shouldn't`() {
        val first = connect()
        val second = tokens(refresh(first["refresh_token"].asString()))

        assertThat(listTools(second["access_token"].asString()).statusCode()).isEqualTo(200)
        // The earlier access token runs out on its own; a refresh doesn't cut it off.
        assertThat(listTools(first["access_token"].asString()).statusCode()).isEqualTo(200)
    }

    @Test
    fun `a signed-out browser is refused for now`() {
        assertThat(authorize(signedIn = false).statusCode()).isEqualTo(401)
    }
}

// Configured like the other dev-profile integration tests, so it shares their cached context.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("dev")
class McpOAuthDisabledIntegrationTest {

    @LocalServerPort
    var port: Int = 0

    @Test
    fun `nothing of the authorization server exists while it's off`() {
        val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
        val metadata = http.send(
            HttpRequest.newBuilder(URI.create("http://localhost:$port/.well-known/oauth-authorization-server")).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        val token = http.send(
            HttpRequest.newBuilder(URI.create("http://localhost:$port/oauth2/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=refresh_token&refresh_token=x&client_id=x"))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

        val resourceMetadata = http.send(
            HttpRequest.newBuilder(URI.create("http://localhost:$port/.well-known/oauth-protected-resource/mcp")).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        val mcp = http.send(
            HttpRequest.newBuilder(URI.create("http://localhost:$port/mcp"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

        // Unmatched paths fall through to the SPA's page, so check bodies rather than statuses.
        assertThat(metadata.body()).doesNotContain("\"issuer\"")
        assertThat(resourceMetadata.body()).doesNotContain("\"authorization_servers\"")
        assertThat(mcp.statusCode()).isEqualTo(401)
        assertThat(mcp.headers().firstValue("www-authenticate")).isEmpty()
        assertThat(token.statusCode()).isNotEqualTo(200)
        assertThat(token.body()).doesNotContain("invalid_grant")
    }
}
