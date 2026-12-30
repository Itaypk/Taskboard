package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.config.AppProperties
import dev.itayp.tasker.config.DEV_USER_ID
import dev.itayp.tasker.util.CapabilityTokens
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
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
import org.springframework.security.oauth2.core.OAuth2AuthenticationException
import org.springframework.security.oauth2.core.OAuth2RefreshToken
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/** What a browser's address-bar navigation sends. */
const val BROWSER_ACCEPT = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"

/** Shared plumbing: a client, a signed-in browser, and the authorization code flow over real HTTP. */
abstract class McpOAuthFlowSupport {

    @LocalServerPort
    var port: Int = 0

    @Autowired lateinit var clients: RegisteredClientRepository
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var json: JsonMapper
    @Autowired lateinit var appProperties: AppProperties

    lateinit var clientId: String
    lateinit var session: String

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
        accept: String? = null,
        ip: String? = null,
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
        accept?.let { request.header("Accept", it) }
        ip?.let { request.header("X-Forwarded-For", it) }
        return send(request)
    }

    /** The state the authorization endpoint handed to the consent page, asserting it went there. */
    fun consentState(authorization: HttpResponse<String>): String {
        assertThat(authorization.statusCode()).describedAs(authorization.body()).isEqualTo(302)
        val location = authorization.headers().firstValue("location").orElseThrow()
        assertThat(URI(location).path).isEqualTo(CONNECT_PAGE)
        return queryParam(location, "state")!!
    }

    /** Posts the consent form the way the SPA's consent page does, and returns the redirect. */
    fun consent(authorization: HttpResponse<String>, scopes: List<String>): HttpResponse<String> {
        val state = consentState(authorization)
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

    fun get(path: String, bearer: String? = null, cookie: String? = null): HttpResponse<String> {
        val request = HttpRequest.newBuilder(url(path))
        bearer?.let { request.header("Authorization", "Bearer $it") }
        cookie?.let { request.header("Cookie", it) }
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

    @MockitoBean lateinit var documents: ClientMetadataDocuments
    @Autowired lateinit var cleanup: McpOAuthCleanupTask
    @Autowired lateinit var authorizations: OAuth2AuthorizationService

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
        assertThat(metadata["client_id_metadata_document_supported"].asBoolean()).isTrue()
        assertThat(metadata["registration_endpoint"].asString()).isEqualTo("$issuer/oauth2/register")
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

    @Test
    fun `a browser sent with an unknown client gets a page saying so, not a bare 400`() {
        clientId = "mcp_registration-cleaned-up-long-ago"

        for (signedIn in listOf(true, false)) {
            val response = authorize(signedIn = signedIn, accept = BROWSER_ACCEPT)

            assertThat(response.statusCode()).isEqualTo(302)
            assertThat(response.headers().firstValue("location").orElseThrow()).isEqualTo("$CONNECT_PAGE?error=unknown_client")
        }
    }

    @Test
    fun `a browser sent with an unregistered redirect URI gets the consent page's error, never the address`() {
        val response = authorize(redirectUri = "https://client.example:8443/callback", accept = BROWSER_ACCEPT)

        assertThat(response.statusCode()).isEqualTo(302)
        assertThat(response.headers().firstValue("location").orElseThrow()).isEqualTo("$CONNECT_PAGE?error=invalid_request")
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

    // The browser's part (phase 4)

    @Test
    fun `a signed-out browser is sent to sign in, and back to the same authorization afterwards`() {
        val response = authorize(signedIn = false)

        assertThat(response.statusCode()).isEqualTo(302)
        val location = response.headers().firstValue("location").orElseThrow()
        assertThat(URI(location).path).isEqualTo(CONNECT_PAGE)
        val next = queryParam(location, "next")!!
        assertThat(next).startsWith("/oauth2/authorize?")
        assertThat(queryParam(next, "client_id")).isEqualTo(clientId)
        assertThat(queryParam(next, "code_challenge")).isEqualTo(challenge)
        assertThat(queryParam(next, "resource")).isEqualTo(resource)
    }

    @Test
    fun `the consent page learns who is asking and for what, and only for its own user`() {
        val state = consentState(authorize(scope = "read write"))

        val details = json.readTree(get("/api/oauth/consent?state=" + URLEncoder.encode(state, Charsets.UTF_8), cookie = session).body())
        val someoneElse = get("/api/oauth/consent?state=" + URLEncoder.encode(state, Charsets.UTF_8))
        val unknown = get("/api/oauth/consent?state=nope", cookie = session)

        assertThat(details["clientName"].asString()).isEqualTo("Test client")
        assertThat(details["localApp"].asBoolean()).isTrue()
        assertThat(details["requestedScope"].asString()).isEqualTo("write")
        assertThat(details["claimed"].asBoolean()).isTrue()
        assertThat(someoneElse.statusCode()).isEqualTo(401)
        assertThat(unknown.statusCode()).isEqualTo(404)
    }

    @Test
    fun `a client asking only for plan can still be narrowed to write`() {
        val location = consent(authorize(scope = "plan"), listOf("write")).headers().firstValue("location").orElseThrow()

        assertThat(tokens(exchange(queryParam(location, "code")!!))["scope"].asString()).isEqualTo("write")
    }

    @Test
    fun `a client naming no scope is offered all three`() {
        val state = consentState(authorize(scope = ""))

        val details = json.readTree(get("/api/oauth/consent?state=" + URLEncoder.encode(state, Charsets.UTF_8), cookie = session).body())
        assertThat(details["requestedScope"].asString()).isEqualTo("plan")
    }

    @Test
    fun `the consent page's own post gets the redirect as JSON, which the CSP's form-action can't block`() {
        val state = consentState(authorize())

        val response = send(
            HttpRequest.newBuilder(url("/oauth2/authorize"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .header("Cookie", session)
                .POST(HttpRequest.BodyPublishers.ofString(form("client_id" to clientId, "state" to state, "scope" to "read"))),
        )

        assertThat(response.statusCode()).isEqualTo(200)
        val redirect = json.readTree(response.body())["redirect"].asString()
        assertThat(redirect).startsWith("http://localhost:53682/callback?")
        assertThat(tokens(exchange(queryParam(redirect, "code")!!))["scope"].asString()).isEqualTo("read")
    }

    @Test
    fun `denying sends the client access_denied`() {
        val location = consent(authorize(), emptyList()).headers().firstValue("location").orElseThrow()

        assertThat(location).startsWith("http://localhost:53682/callback?")
        assertThat(queryParam(location, "error")).isEqualTo("access_denied")
    }

    @Test
    fun `an account that isn't claimed can't connect`() {
        jdbc.update("UPDATE users SET claimed = false WHERE id = ?", DEV_USER_ID)
        try {
            val location = consent(authorize(), listOf("read")).headers().firstValue("location").orElseThrow()
            assertThat(queryParam(location, "error")).isEqualTo("access_denied")
        } finally {
            jdbc.update("UPDATE users SET claimed = true WHERE id = ?", DEV_USER_ID)
        }
    }

    @Test
    fun `an account with AI access off can't connect, and the consent page learns why`() {
        jdbc.update("UPDATE user_settings SET external_ai_enabled = false WHERE user_id = ?", DEV_USER_ID)
        try {
            val authorization = authorize()
            val state = URLEncoder.encode(consentState(authorization), Charsets.UTF_8)
            val details = json.readTree(get("/api/oauth/consent?state=$state", cookie = session).body())
            assertThat(details["aiEnabled"].asBoolean()).isFalse()

            val location = consent(authorization, listOf("read")).headers().firstValue("location").orElseThrow()
            assertThat(queryParam(location, "error")).isEqualTo("access_denied")
        } finally {
            jdbc.update("UPDATE user_settings SET external_ai_enabled = true WHERE user_id = ?", DEV_USER_ID)
        }
    }

    // Settings → Connected apps (phase 5)

    fun connectedApps(): JsonNode {
        val response = get("/api/v1/connected-apps", cookie = session)
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        return json.readTree(response.body())
    }

    /** A session-chain DELETE, with the CSRF cookie the first GET handed out echoed as a header. */
    fun deleteWithCsrf(path: String, csrf: Boolean = true): HttpResponse<String> {
        val probe = get("/api/v1/connected-apps", cookie = session)
        val xsrf = probe.headers().allValues("set-cookie").first { it.startsWith("XSRF-TOKEN=") }.substringBefore(';')
        val request = HttpRequest.newBuilder(url(path)).DELETE().header("Cookie", "$session; $xsrf")
        if (csrf) request.header("X-XSRF-TOKEN", xsrf.substringAfter('='))
        return send(request)
    }

    @Test
    fun `Settings lists a connection, and disconnecting it cuts its tokens off at once`() {
        val tokens = connect(listOf("read", "write"))
        consentState(authorize()) // a flow left at consent is not a connection

        val apps = connectedApps()
        assertThat(apps.size()).isEqualTo(1)
        val app = apps[0]
        assertThat(app["clientName"].asString()).isEqualTo("Test client")
        assertThat(app["localApp"].asBoolean()).isTrue()
        assertThat(app["clientHost"].isNull).isTrue()
        assertThat(app["scope"].asString()).isEqualTo("write")
        assertThat(app["lastUsedAt"].isNull).isFalse()
        assertThat(app["endedAt"].isNull).isTrue()

        val path = "/api/v1/connected-apps/" + app["id"].asString()
        assertThat(deleteWithCsrf(path, csrf = false).statusCode()).isEqualTo(403)
        assertThat(deleteWithCsrf(path).statusCode()).isEqualTo(204)

        assertThat(listTools(tokens["access_token"].asString()).statusCode()).isEqualTo(401)
        assertThat(refresh(tokens["refresh_token"].asString()).statusCode()).isEqualTo(400)
        assertThat(connectedApps().size()).isZero()
        assertThat(deleteWithCsrf(path).statusCode()).isEqualTo(404)
    }

    @Test
    fun `a refresh under way when the app is disconnected doesn't bring the connection back`() {
        val refreshToken = connect()["refresh_token"].asString()
        val underWay = authorizations.findByToken(refreshToken, OAuth2TokenType.REFRESH_TOKEN)!!
        assertThat(deleteWithCsrf("/api/v1/connected-apps/" + connectedApps()[0]["id"].asString()).statusCode()).isEqualTo(204)

        val now = java.time.Instant.now()
        val refreshed = OAuth2Authorization.from(underWay)
            .refreshToken(OAuth2RefreshToken("blr_new", now, now.plusSeconds(60)))
            .build()
        assertThatThrownBy { authorizations.save(refreshed) }.isInstanceOf(OAuth2AuthenticationException::class.java)

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM oauth_grant", Int::class.java)).isZero()
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM oauth_token", Int::class.java)).isZero()
    }

    @Test
    fun `an ended connection stays listed as ended, for its own user and no token`() {
        val tokens = connect()
        postForm("/oauth2/revoke", form("token" to tokens["refresh_token"].asString(), "client_id" to clientId))

        assertThat(connectedApps()[0]["endedAt"].isNull).isFalse()
        assertThat(get("/api/v1/connected-apps").statusCode()).isEqualTo(401)
        assertThat(get("/api/v1/connected-apps", bearer = tokens["access_token"].asString()).statusCode()).isEqualTo(401)
        assertThat(deleteWithCsrf("/api/v1/connected-apps/" + UUID.randomUUID()).statusCode()).isEqualTo(404)
    }

    @Test
    fun `the public config tells the SPA to show connected apps`() {
        assertThat(json.readTree(get("/api/public/config").body())["connectedApps"].asBoolean()).isTrue()
    }

    // End to end (phase 6): a client that knows only the MCP URL, as one would after reading the card

    /** The issuer's absolute URLs, pointed at this test server. */
    fun local(absolute: String): String {
        assertThat(absolute).startsWith(issuer)
        return absolute.removePrefix(issuer)
    }

    @Test
    fun `a client that knows only the MCP URL finds its way to working tools, by the metadata alone`() {
        // 1. The 401 names the protected resource metadata.
        val challenge401 = listTools(null).headers().firstValue("www-authenticate").orElseThrow()
        val resourceMetadataUrl = Regex("resource_metadata=\"([^\"]+)\"").find(challenge401)!!.groupValues[1]

        // 2. That names the resource and its one authorization server.
        val resourceMetadata = json.readTree(get(local(resourceMetadataUrl)).body())
        assertThat(resourceMetadata["resource"].asString()).isEqualTo(resource)
        val authorizationServer = resourceMetadata["authorization_servers"][0].asString()

        // 3. Whose metadata names every endpoint the client needs.
        val server = json.readTree(get(local("$authorizationServer/.well-known/oauth-authorization-server")).body())
        assertThat(server["issuer"].asString()).isEqualTo(authorizationServer)
        assertThat(strings(server["code_challenge_methods_supported"])).contains("S256")
        assertThat(server["client_id_metadata_document_supported"].asBoolean()).isTrue()

        // 4. Register, with nothing but a loopback redirect.
        val registration = send(
            HttpRequest.newBuilder(url(local(server["registration_endpoint"].asString())))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"client_name":"Some MCP client","redirect_uris":["http://localhost/callback"]}""")),
        )
        assertThat(registration.statusCode()).describedAs(registration.body()).isEqualTo(201)
        clientId = json.readTree(registration.body())["client_id"].asString()

        // 5. The browser starts signed out, signs in, and comes back to the same authorization.
        val authorizeQuery = "?" + form(
            "response_type" to "code", "client_id" to clientId, "scope" to "read write plan", "state" to "client-state",
            "redirect_uri" to "http://localhost:53682/callback", "code_challenge" to challenge,
            "code_challenge_method" to "S256", "resource" to resourceMetadata["resource"].asString(),
        )
        val authorizationEndpoint = local(server["authorization_endpoint"].asString())
        val signedOut = get(authorizationEndpoint + authorizeQuery)
        val next = queryParam(signedOut.headers().firstValue("location").orElseThrow(), "next")!!
        val state = consentState(get(next, cookie = session))

        // 6. The consent page asks, and the user allows write (not plan).
        val details = json.readTree(get("/api/oauth/consent?state=" + URLEncoder.encode(state, Charsets.UTF_8), cookie = session).body())
        assertThat(details["clientName"].asString()).isEqualTo("Some MCP client")
        assertThat(details["requestedScope"].asString()).isEqualTo("plan")
        val answer = send(
            HttpRequest.newBuilder(url(authorizationEndpoint))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .header("Cookie", session)
                .POST(HttpRequest.BodyPublishers.ofString(form("client_id" to clientId, "state" to state, "scope" to "read", "scope" to "write"))),
        )
        val redirect = json.readTree(answer.body())["redirect"].asString()
        assertThat(queryParam(redirect, "state")).isEqualTo("client-state")
        assertThat(queryParam(redirect, "iss")).isEqualTo(authorizationServer)

        // 7. The code becomes tokens at the advertised token endpoint.
        assertThat(server["token_endpoint"].asString()).isEqualTo("$authorizationServer/oauth2/token")
        val issued = tokens(exchange(queryParam(redirect, "code")!!))
        assertThat(issued["scope"].asString().split(" ")).containsExactlyInAnyOrder("read", "write")

        // 8. The tools work within that scope, and keep working across a refresh.
        val tools = listTools(issued["access_token"].asString())
        assertThat(tools.statusCode()).describedAs(tools.body()).isEqualTo(200)
        assertThat(tools.body()).contains("\"name\":\"create_task\"").doesNotContain("\"name\":\"submit_week_plan\"")
        val refreshed = tokens(refresh(issued["refresh_token"].asString()))
        assertThat(listTools(refreshed["access_token"].asString()).statusCode()).isEqualTo(200)

        // 9. And the user sees the connection in Settings.
        assertThat(connectedApps()[0]["clientName"].asString()).isEqualTo("Some MCP client")
    }

    @Test
    fun `the server card says a token is optional once clients can sign in`() {
        val card = json.readTree(get("/mcp/server-card").body())
        val header = card["remotes"][0]["headers"][0]
        assertThat(header["isRequired"].asBoolean()).isFalse()
        assertThat(header["description"].asString()).contains("MCP authorization")

        // The hosted instance has this switch on, so this is the card server.json must match.
        assertThat(card["remotes"]).isEqualTo(json.readTree(File("server.json"))["remotes"])
    }

    // Client registration (phase 3)

    private fun register(body: String, origin: String? = null): HttpResponse<String> {
        val request = HttpRequest.newBuilder(url("/oauth2/register"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
        origin?.let { request.header("Origin", it) }
        return send(request)
    }

    @Test
    fun `dynamic registration makes a public client with every scope, which can connect`() {
        val response = register(
            """{"client_name":"MCP Inspector","redirect_uris":["http://localhost/callback"],
               "grant_types":["authorization_code","refresh_token"],"response_types":["code"],
               "token_endpoint_auth_method":"client_secret_basic","scope":"read write"}""",
            origin = "http://localhost:6274",
        )

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(201)
        // Browser-based clients register from their own origin.
        assertThat(response.headers().firstValue("access-control-allow-origin")).hasValue("*")
        val registered = json.readTree(response.body())
        assertThat(registered["client_id"].asString()).startsWith(McpClientRegistrationConverter.CLIENT_ID_PREFIX)
        assertThat(registered["token_endpoint_auth_method"].asString()).isEqualTo("none")
        assertThat(registered.has("client_secret")).isFalse()
        assertThat(registered["scope"].asString().split(" ")).containsExactlyInAnyOrder("read", "write", "plan")
        assertThat(strings(registered["grant_types"])).containsExactlyInAnyOrder("authorization_code", "refresh_token")

        clientId = registered["client_id"].asString()
        assertThat(connect(listOf("write"))["access_token"].asString()).startsWith("blo_")
    }

    @Test
    fun `browsers may call the registration and token endpoints from any origin`() {
        listOf("/oauth2/register", "/oauth2/token").forEach { path ->
            val preflight = send(
                HttpRequest.newBuilder(url(path)).method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                    .header("Origin", "http://localhost:6274")
                    .header("Access-Control-Request-Method", "POST")
                    .header("Access-Control-Request-Headers", "content-type"),
            )
            assertThat(preflight.statusCode()).describedAs(path).isEqualTo(200)
            assertThat(preflight.headers().firstValue("access-control-allow-origin")).describedAs(path).hasValue("*")
        }
    }

    @Test
    fun `registration refuses what we wouldn't send a code to`() {
        val remoteHttp = register("""{"redirect_uris":["http://client.example/callback"]}""")
        val none = register("""{"client_name":"x"}""")
        val credentials = register("""{"redirect_uris":["http://localhost/callback"],"grant_types":["client_credentials"]}""")

        assertThat(remoteHttp.statusCode()).isEqualTo(400)
        assertThat(json.readTree(remoteHttp.body())["error"].asString()).isEqualTo("invalid_redirect_uri")
        assertThat(none.statusCode()).isEqualTo(400)
        assertThat(credentials.statusCode()).isEqualTo(400)
        assertThat(json.readTree(credentials.body())["error"].asString()).isEqualTo("invalid_client_metadata")
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM oauth_client", Int::class.java)).isEqualTo(1)
    }

    private val documentUrl = "https://client.example/oauth/client.json"

    private fun document(maxAge: java.time.Duration? = null) = ClientMetadataDocuments.Document(
        clientId = documentUrl,
        clientName = "Document client",
        redirectUris = listOf("http://localhost/callback"),
        maxAge = maxAge,
    )

    @Test
    fun `a metadata document client connects without registering, fetched once`() {
        whenever(documents.fetch(documentUrl)).thenReturn(document())
        clientId = documentUrl

        assertThat(connect()["access_token"].asString()).startsWith("blo_")

        verify(documents, times(1)).fetch(any())
        val row = jdbc.queryForMap("SELECT kind, client_name, metadata_expires_at FROM oauth_client WHERE client_id = ?", documentUrl)
        assertThat(row["KIND"]).isEqualTo("CIMD")
        assertThat(row["CLIENT_NAME"]).isEqualTo("Document client")
        assertThat(row["METADATA_EXPIRES_AT"]).isNotNull()
    }

    @Test
    fun `a new document client is fetched for a signed-in user only`() {
        whenever(documents.fetch(documentUrl)).thenReturn(document())
        clientId = documentUrl

        val signedOut = authorize(signedIn = false)
        val tokenRequest = exchange("no-such-code")
        val refresh = refresh("blr_no-such-token")

        assertThat(URI(signedOut.headers().firstValue("location").orElseThrow()).path).isEqualTo(CONNECT_PAGE)
        assertThat(queryParam(signedOut.headers().firstValue("location").orElseThrow(), "next")).startsWith("/oauth2/authorize?")
        assertThat(tokenRequest.body() + refresh.body()).contains("invalid_client")
        verify(documents, never()).fetch(any())

        consentState(authorize())
        verify(documents, times(1)).fetch(documentUrl)
    }

    @Test
    fun `new document clients are limited per IP`() {
        whenever(documents.fetch(any())).thenThrow(ClientMetadataDocuments.Failure("status 404", transient = false))

        repeat(15) {
            clientId = "https://host-$it.example/client.json"
            assertThat(authorize(ip = "198.51.100.7").statusCode()).isEqualTo(400)
        }

        verify(documents, times(10)).fetch(any())
    }

    @Test
    fun `a document that can't be used refuses the client without redirecting to it`() {
        whenever(documents.fetch(documentUrl)).thenThrow(ClientMetadataDocuments.Failure("status 404", transient = false))
        clientId = documentUrl

        val response = authorize()

        assertThat(response.statusCode()).isEqualTo(400)
        assertThat(response.headers().firstValue("location")).isEmpty()
    }

    @Test
    fun `an expired copy stays in use through a transient failure, not a permanent one`() {
        whenever(documents.fetch(documentUrl)).thenReturn(document())
        clientId = documentUrl
        consentState(authorize())
        jdbc.update("UPDATE oauth_client SET metadata_expires_at = ? WHERE client_id = ?", java.sql.Timestamp(0), documentUrl)

        whenever(documents.fetch(documentUrl)).thenThrow(ClientMetadataDocuments.Failure("fetch failed: TIMEOUT", transient = true))
        consentState(authorize())

        // doThrow: stubbing through a call would run the previous stub and throw.
        doThrow(ClientMetadataDocuments.Failure("status 410", transient = false)).whenever(documents).fetch(documentUrl)
        assertThat(authorize().statusCode()).isEqualTo(400)
    }

    @Test
    fun `cleanup deletes clients that never got a grant, a day on`() {
        val unused = json.readTree(register("""{"redirect_uris":["http://localhost/callback"]}""").body())["client_id"].asString()
        connect()
        jdbc.update("UPDATE oauth_client SET created_at = ?", java.sql.Timestamp.from(java.time.Instant.now().minus(java.time.Duration.ofDays(2))))

        cleanup.cleanUp()

        val remaining = jdbc.queryForList("SELECT client_id FROM oauth_client", String::class.java)
        assertThat(remaining).containsExactly(clientId).doesNotContain(unused)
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
        val registration = http.send(
            HttpRequest.newBuilder(URI.create("http://localhost:$port/oauth2/register"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"redirect_uris":["http://localhost/callback"]}"""))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertThat(registration.statusCode()).isNotEqualTo(201)
        val config = http.send(
            HttpRequest.newBuilder(URI.create("http://localhost:$port/api/public/config")).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertThat(config.body()).contains("\"connectedApps\":false")
    }
}
