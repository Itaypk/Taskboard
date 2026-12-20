package dev.itayp.tasker

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings
import org.springframework.security.oauth2.server.authorization.token.DelegatingOAuth2TokenGenerator
import org.springframework.security.oauth2.server.authorization.token.OAuth2AccessTokenGenerator
import org.springframework.security.oauth2.server.authorization.token.OAuth2RefreshTokenGenerator
import org.springframework.security.web.SecurityFilterChain
import org.springframework.test.context.ActiveProfiles
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.util.Base64
import java.util.UUID

/** Phase 0 trial run for #379. Throwaway: answers questions about the library, asserts little. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("dev")
@Import(OAuthSpikeTest.Config::class)
class OAuthSpikeTest(@Autowired val json: JsonMapper) {

    @LocalServerPort
    var port: Int = 0

    @TestConfiguration
    class Config {
        @Bean
        fun registeredClientRepository(): RegisteredClientRepository = InMemoryRegisteredClientRepository(
            RegisteredClient.withId(UUID.randomUUID().toString())
                .clientId("placeholder")
                .clientAuthenticationMethod(org.springframework.security.oauth2.core.ClientAuthenticationMethod.NONE)
                .authorizationGrantType(org.springframework.security.oauth2.core.AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationGrantType(org.springframework.security.oauth2.core.AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri("http://127.0.0.1/callback")
                .scope("read").scope("write")
                .tokenSettings(
                    TokenSettings.builder().accessTokenFormat(OAuth2TokenFormat.REFERENCE).reuseRefreshTokens(false)
                        .accessTokenTimeToLive(Duration.ofHours(1)).refreshTokenTimeToLive(Duration.ofDays(30)).build(),
                )
                .build(),
        )

        @Bean
        fun authorizationService(): OAuth2AuthorizationService = InMemoryOAuth2AuthorizationService()

        @Bean
        fun authorizationServerSettings(): AuthorizationServerSettings = AuthorizationServerSettings.builder().build()

        @Bean
        @Order(Ordered.HIGHEST_PRECEDENCE)
        fun authorizationServerChain(
            http: HttpSecurity,
            clients: RegisteredClientRepository,
            authorizations: OAuth2AuthorizationService,
        ): SecurityFilterChain {
            val configurer = OAuth2AuthorizationServerConfigurer()
            http.securityMatcher(configurer.endpointsMatcher)
                .with(configurer) { c ->
                    c.registeredClientRepository(clients)
                        .authorizationService(authorizations)
                        .tokenGenerator(DelegatingOAuth2TokenGenerator(
                            OAuth2AccessTokenGenerator(),
                            // The stock generator refuses public clients; this one doesn't.
                            org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator { ctx ->
                                if (ctx.tokenType != org.springframework.security.oauth2.server.authorization.OAuth2TokenType.REFRESH_TOKEN) return@OAuth2TokenGenerator null
                                val now = java.time.Instant.now()
                                org.springframework.security.oauth2.core.OAuth2RefreshToken(
                                    "blr_" + UUID.randomUUID(), now, now.plus(ctx.registeredClient.tokenSettings.refreshTokenTimeToLive),
                                )
                            },
                        ))
                        .clientRegistrationEndpoint { it.openRegistrationAllowed(true) }
                        .clientAuthentication { ca ->
                            ca.authenticationConverter(PublicRefreshConverter())
                            ca.authenticationProvider(PublicRefreshProvider(clients))
                        }
                }
                // Registration turns on a JWT resource server for initial access tokens, and the
                // app already has two JwtDecoder beans; open registration needs none, so refuse all.
                .oauth2ResourceServer { rs -> rs.jwt { it.decoder { throw org.springframework.security.oauth2.jwt.BadJwtException("no initial access tokens") } } }
                .authorizeHttpRequests { it.requestMatchers("/oauth2/register").permitAll().anyRequest().authenticated() }
                .csrf { it.ignoringRequestMatchers(configurer.endpointsMatcher) }
            return http.build()
        }
    }

    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
    private fun url(path: String) = URI.create("http://localhost:$port$path")
    private fun send(req: HttpRequest.Builder) = http.send(req.build(), HttpResponse.BodyHandlers.ofString())
    private fun form(vararg pairs: Pair<String, String>) =
        pairs.joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, Charsets.UTF_8)}" }
    private fun postForm(path: String, body: String) = send(
        HttpRequest.newBuilder(url(path)).header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body)),
    )
    private fun log(label: String, r: HttpResponse<String>) =
        println("SPIKE $label -> ${r.statusCode()} ${r.headers().map().filterKeys { it in setOf("location", "www-authenticate", "content-type") }} ${r.body().take(3000)}")

    @Test
    fun `walk the flow`() {
        val metadata = send(HttpRequest.newBuilder(url("/.well-known/oauth-authorization-server")))
        log("metadata", metadata)

        // Unauthenticated authorize, before any client: what does a signed-out browser get?
        log("authorize-anon", send(HttpRequest.newBuilder(url("/oauth2/authorize?response_type=code&client_id=placeholder&code_challenge=abcabcabcabcabcabcabcabcabcabcabcabcabcabca&code_challenge_method=S256"))))
        log("prm", send(HttpRequest.newBuilder(url("/.well-known/oauth-protected-resource"))))
        log("prm-mcp", send(HttpRequest.newBuilder(url("/.well-known/oauth-protected-resource/mcp"))))

        // Open dynamic registration of a public client, as MCP Inspector / Claude do.
        val reg = send(
            HttpRequest.newBuilder(url("/oauth2/register")).header("Content-Type", "application/json")
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        """{"client_name":"Spike","redirect_uris":["http://127.0.0.1/callback","https://claude.ai/api/mcp/auth_callback"],""" +
                            """"token_endpoint_auth_method":"none","grant_types":["authorization_code","refresh_token"],"response_types":["code"]}""",
                    ),
                ),
        )
        log("register", reg)
        val clientId = "placeholder"

        // Session via dev-login.
        val login = send(HttpRequest.newBuilder(url("/api/auth/dev-login")).POST(HttpRequest.BodyPublishers.noBody()))
        val cookie = login.headers().allValues("set-cookie").map { it.substringBefore(';') }.filter { it.startsWith("SESSION=") }.joinToString("; ")
        println("SPIKE login -> ${login.statusCode()} cookie=${cookie.isNotEmpty()}")

        val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { it.toByte() })
        val challenge = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val redirect = "http://127.0.0.1:53682/callback" // registered without a port
        fun authorize(extra: String) = send(
            HttpRequest.newBuilder(
                url(
                    "/oauth2/authorize?response_type=code&client_id=$clientId&scope=read%20write&state=xyz" +
                        "&redirect_uri=${URLEncoder.encode(redirect, Charsets.UTF_8)}" +
                        "&resource=${URLEncoder.encode("http://localhost:$port/mcp", Charsets.UTF_8)}$extra",
                ),
            ).header("Cookie", cookie),
        )
        log("authorize-no-pkce", authorize(""))
        var auth = authorize("&code_challenge=$challenge&code_challenge_method=S256")
        log("authorize", auth)
        if (auth.statusCode() == 200) {
            val consentState = Regex("name=\"state\" value=\"([^\"]+)\"").find(auth.body())!!.groupValues[1]
            auth = send(
                HttpRequest.newBuilder(url("/oauth2/authorize")).header("Cookie", cookie)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form("client_id" to clientId, "state" to consentState, "scope" to "read"))),
            )
            log("consent", auth)
        }
        val location = auth.headers().firstValue("location").orElse("")
        val code = Regex("[?&]code=([^&]+)").find(location)?.groupValues?.get(1)
        if (code == null) {
            println("SPIKE no code; consent page? body above")
            return
        }

        val token = postForm(
            "/oauth2/token",
            form(
                "grant_type" to "authorization_code", "code" to java.net.URLDecoder.decode(code, Charsets.UTF_8),
                "redirect_uri" to redirect, "client_id" to clientId, "code_verifier" to verifier,
                "resource" to "http://localhost:$port/mcp",
            ),
        )
        log("token", token)
        val t: JsonNode = json.readTree(token.body())
        val refresh1 = t["refresh_token"]?.asString() ?: return
        val r2 = postForm("/oauth2/token", form("grant_type" to "refresh_token", "refresh_token" to refresh1, "client_id" to clientId))
        log("refresh", r2)
        val refresh2 = json.readTree(r2.body())["refresh_token"]?.asString()
        println("SPIKE rotated=${refresh2 != null && refresh2 != refresh1}")
        log("refresh-reuse-old", postForm("/oauth2/token", form("grant_type" to "refresh_token", "refresh_token" to refresh1, "client_id" to clientId)))
        if (refresh2 != null) {
            log("refresh-new-after-reuse", postForm("/oauth2/token", form("grant_type" to "refresh_token", "refresh_token" to refresh2, "client_id" to clientId)))
        }
        assertThat(token.statusCode()).isEqualTo(200)
    }
}

/** Lets a public client (no secret) use the refresh grant: the stock public-client path needs a code_verifier. */
private class PublicRefreshConverter : org.springframework.security.web.authentication.AuthenticationConverter {
    override fun convert(request: jakarta.servlet.http.HttpServletRequest): org.springframework.security.core.Authentication? {
        if (request.getParameter("grant_type") != "refresh_token") return null
        if (request.getHeader("Authorization") != null || request.getParameter("client_secret") != null) return null
        val clientId = request.getParameter("client_id") ?: return null
        return org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken(
            clientId, org.springframework.security.oauth2.core.ClientAuthenticationMethod.NONE, null, mapOf("public_refresh" to true),
        )
    }
}

private class PublicRefreshProvider(private val clients: RegisteredClientRepository) : org.springframework.security.authentication.AuthenticationProvider {
    override fun authenticate(authentication: org.springframework.security.core.Authentication): org.springframework.security.core.Authentication? {
        val token = authentication as org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken
        if (token.clientAuthenticationMethod != org.springframework.security.oauth2.core.ClientAuthenticationMethod.NONE ||
            token.additionalParameters["public_refresh"] != true
        ) return null
        val client = clients.findByClientId(token.principal as String)
            ?.takeIf { org.springframework.security.oauth2.core.ClientAuthenticationMethod.NONE in it.clientAuthenticationMethods }
            ?: throw org.springframework.security.oauth2.core.OAuth2AuthenticationException("invalid_client")
        return org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken(
            client, org.springframework.security.oauth2.core.ClientAuthenticationMethod.NONE, null,
        )
    }

    override fun supports(authentication: Class<*>) =
        org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken::class.java.isAssignableFrom(authentication)
}
