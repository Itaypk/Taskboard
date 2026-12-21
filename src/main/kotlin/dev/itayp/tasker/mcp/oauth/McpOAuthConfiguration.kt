package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.config.AppProperties
import dev.itayp.tasker.repository.OAuthClientRepository
import dev.itayp.tasker.repository.OAuthGrantRepository
import dev.itayp.tasker.repository.OAuthTokenRepository
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsent
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.HttpStatusEntryPoint
import tools.jackson.databind.json.JsonMapper
import java.time.Clock

/**
 * Backlog as an OAuth authorization server for MCP clients (#379, `docs/MCP-OAUTH.md`), on
 * Spring's authorization server. Exists only with `tasker.mcp.oauth.enabled`: with it off there is
 * no chain, no endpoint and no metadata, so no client starts a flow that has nowhere to go.
 *
 * What we replace in the library, and why, is on each class: [HashedOAuth2AuthorizationService]
 * (hashes only, refresh replay detection), [OpaqueTokenGenerator] (refresh tokens for public
 * clients), [PublicClientAuthenticationConverter] (public clients can refresh and revoke),
 * [McpAuthorizationRequestValidator] (`localhost` on any port, resource binding),
 * [IssuerAuthorizationResponseHandlers] (`iss`) and [McpAuthorizationServerMetadata].
 */
@Configuration
@ConditionalOnBooleanProperty("tasker.mcp.oauth.enabled")
class McpOAuthConfiguration(
    private val properties: McpOAuthProperties,
    private val appProperties: AppProperties,
    private val clock: Clock,
) {

    @Bean
    fun mcpRegisteredClientRepository(clients: OAuthClientRepository): RegisteredClientRepository =
        McpRegisteredClientRepository(clients, properties, clock)

    @Bean
    fun mcpAuthorizationService(
        grants: OAuthGrantRepository,
        tokens: OAuthTokenRepository,
        clients: RegisteredClientRepository,
        jsonMapper: JsonMapper,
    ): OAuth2AuthorizationService = HashedOAuth2AuthorizationService(grants, tokens, clients, jsonMapper, properties, clock)

    /** OAuth access tokens on `/mcp`, for `ApiTokenAuthenticationFilter` on the external chain. */
    @Bean
    fun oauthAccessTokenResolver(grants: OAuthGrantRepository, tokens: OAuthTokenRepository): OAuthAccessTokenResolver =
        OAuthAccessTokenResolver(grants, tokens, appProperties, clock)

    /**
     * Remembers no consent, so every authorization asks. A client's name is self-asserted, and
     * asking each time is also where the user picks the scope for this connection.
     */
    @Bean
    fun mcpAuthorizationConsentService(): OAuth2AuthorizationConsentService = object : OAuth2AuthorizationConsentService {
        override fun save(authorizationConsent: OAuth2AuthorizationConsent) = Unit
        override fun remove(authorizationConsent: OAuth2AuthorizationConsent) = Unit
        override fun findById(registeredClientId: String, principalName: String): OAuth2AuthorizationConsent? = null
    }

    @Bean
    fun authorizationServerSettings(): AuthorizationServerSettings =
        AuthorizationServerSettings.builder().issuer(appProperties.baseUrl).build()

    /**
     * The authorization server's endpoints, ahead of the session chain, which would otherwise
     * answer them (and refuse their POSTs for want of a CSRF token).
     *
     * The authorization endpoint reads the `SESSION` cookie, so a signed-in browser goes straight to
     * consent; it never creates a session. The token, revocation and metadata endpoints carry no
     * cookie. CSRF is off for all of them: the consent form is bound to its authorization by an
     * unguessable `state` the library checks against the signed-in user, and the rest authenticate
     * the client or need nothing.
     */
    @Bean
    @Order(6)
    fun mcpAuthorizationServerFilterChain(
        http: HttpSecurity,
        clients: RegisteredClientRepository,
        authorizations: OAuth2AuthorizationService,
        consents: OAuth2AuthorizationConsentService,
        settings: AuthorizationServerSettings,
    ): SecurityFilterChain {
        val responses = IssuerAuthorizationResponseHandlers(appProperties.baseUrl)
        val configurer = OAuth2AuthorizationServerConfigurer()
        http.securityMatcher(configurer.endpointsMatcher)
            .with(configurer) { server ->
                server.registeredClientRepository(clients)
                    .authorizationService(authorizations)
                    .authorizationConsentService(consents)
                    .tokenGenerator(OpaqueTokenGenerator(properties, clock))
                    .authorizationServerMetadataEndpoint { it.authorizationServerMetadataCustomizer(McpAuthorizationServerMetadata) }
                    .authorizationEndpoint { endpoint ->
                        endpoint.authorizationCodeRequestAuthenticationValidator(
                            McpAuthorizationRequestValidator(appProperties.baseUrl.trimEnd('/') + MCP_PATH),
                        )
                        endpoint.authorizationResponseHandler(responses.success)
                        endpoint.errorResponseHandler(responses.failure)
                    }
                    .clientAuthentication { client ->
                        client.authenticationConverter(PublicClientAuthenticationConverter(settings.tokenRevocationEndpoint))
                        client.authenticationProvider(PublicClientAuthenticationProvider(clients))
                    }
            }
            .authorizeHttpRequests {
                // Introspection is for resource servers holding client credentials; ours is this app.
                it.requestMatchers(settings.tokenIntrospectionEndpoint).denyAll()
                it.anyRequest().authenticated()
            }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.NEVER) }
            .csrf { it.disable() }
            // Spring Security's default `Cache-Control: no-store` stays on: RFC 6749 requires it on
            // token responses, and Nginx sets nothing on these paths.
            // Signed out at the authorization endpoint: a plain 401 until the consent page (phase 4
            // of docs/MCP-OAUTH.md) sends the browser to sign in and back.
            .exceptionHandling { it.authenticationEntryPoint(HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)) }
        return http.build()
    }

    companion object {
        /** The protected resource these tokens are for. */
        const val MCP_PATH = "/mcp"
    }
}
