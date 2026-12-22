package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.ai.access.AiAccessService
import dev.itayp.tasker.config.AppProperties
import dev.itayp.tasker.net.GuardedHttpClient
import dev.itayp.tasker.net.PublicAddresses
import dev.itayp.tasker.ratelimit.InMemoryRateLimiter
import dev.itayp.tasker.repository.OAuthClientRepository
import dev.itayp.tasker.repository.OAuthGrantRepository
import dev.itayp.tasker.repository.OAuthTokenRepository
import dev.itayp.tasker.repository.UserRepository
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsent
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService
import org.springframework.security.oauth2.jwt.BadJwtException
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationConsentAuthenticationProvider
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientRegistrationAuthenticationProvider
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.intercept.AuthorizationFilter
import org.springframework.security.web.context.SecurityContextHolderFilter
import org.springframework.security.web.util.matcher.OrRequestMatcher
import org.springframework.security.web.util.matcher.RequestMatcher
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Duration

/**
 * Backlog as an OAuth authorization server for MCP clients (#379, `docs/MCP-OAUTH.md`), on
 * Spring's authorization server. Exists only with `tasker.mcp.oauth.enabled`: with it off there is
 * no chain, no endpoint and no metadata, so no client starts a flow that has nowhere to go.
 *
 * What we replace in the library, and why, is on each class: [HashedOAuth2AuthorizationService]
 * (hashes only, refresh replay detection), [OpaqueTokenGenerator] (refresh tokens for public
 * clients), [PublicClientAuthenticationConverter] (public clients can refresh and revoke),
 * [McpAuthorizationRequestValidator] (`localhost` on any port, resource binding),
 * [IssuerAuthorizationResponseHandlers] (`iss`), [McpAuthorizationServerMetadata], and for client
 * registration [McpRegisteredClientRepository] (metadata documents), [McpClientRegistrationValidator]
 * and [McpClientRegistrationConverter] (open dynamic registration, public clients only).
 */
@Configuration
@ConditionalOnBooleanProperty("tasker.mcp.oauth.enabled")
class McpOAuthConfiguration(
    private val properties: McpOAuthProperties,
    private val appProperties: AppProperties,
    private val clock: Clock,
) {

    /**
     * Client ID Metadata Documents are fetched from URLs whoever starts an authorization picks, so
     * only from public addresses, with no setting to loosen that (unlike calendars, a document has
     * no reason to live on a LAN).
     */
    @Bean
    fun clientMetadataDocuments(jsonMapper: JsonMapper): ClientMetadataDocuments = ClientMetadataDocuments(
        GuardedHttpClient(
            userAgent = "${appProperties.name} OAuth server (+${appProperties.baseUrl})",
            limits = ClientMetadataDocuments.LIMITS,
            addressAllowed = PublicAddresses::isPublic,
            requireHttps = true,
        ),
        jsonMapper,
    )

    @Bean
    fun mcpRegisteredClientRepository(clients: OAuthClientRepository, documents: ClientMetadataDocuments): McpRegisteredClientRepository =
        McpRegisteredClientRepository(
            clients, documents,
            InMemoryRateLimiter(properties.documentFetchesPerHost, Duration.ofMinutes(10).toMillis()),
            properties, clock,
        )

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
        clients: McpRegisteredClientRepository,
        authorizations: OAuth2AuthorizationService,
        consents: OAuth2AuthorizationConsentService,
        settings: AuthorizationServerSettings,
        users: UserRepository,
        aiAccess: AiAccessService,
    ): SecurityFilterChain {
        val signIn = McpSignInEntryPoint(settings.authorizationEndpoint)
        val responses = IssuerAuthorizationResponseHandlers(appProperties.baseUrl)
        val configurer = OAuth2AuthorizationServerConfigurer()
        val crossOriginPaths = setOf(
            AUTHORIZATION_SERVER_METADATA_PATH,
            settings.tokenEndpoint,
            settings.tokenRevocationEndpoint,
            settings.clientRegistrationEndpoint,
        )
        // The library's matchers name methods (POST for registration), so a CORS preflight to those
        // paths would otherwise fall through to the session chain.
        val preflight = RequestMatcher { it.method == "OPTIONS" && it.requestURI in crossOriginPaths }
        http.securityMatcher(OrRequestMatcher(configurer.endpointsMatcher, preflight))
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
                        endpoint.consentPage(CONNECT_PAGE)
                        endpoint.authorizationRequestConverters { converters ->
                            converters.replaceAll(::NestedScopeRequestConverter)
                        }
                        endpoint.authenticationProviders { providers ->
                            providers.filterIsInstance<OAuth2AuthorizationConsentAuthenticationProvider>()
                                .forEach { it.setAuthorizationConsentCustomizer(ConnectableAccountsOnly(users, aiAccess)) }
                        }
                    }
                    .clientAuthentication { client ->
                        client.authenticationConverter(PublicClientAuthenticationConverter(settings.tokenRevocationEndpoint))
                        client.authenticationProvider(PublicClientAuthenticationProvider(clients))
                    }
                    .clientRegistrationEndpoint { registration ->
                        registration.openRegistrationAllowed(true)
                        registration.authenticationProviders { providers ->
                            providers.filterIsInstance<OAuth2ClientRegistrationAuthenticationProvider>().forEach {
                                it.setAuthenticationValidator(McpClientRegistrationValidator)
                                it.setRegisteredClientConverter(McpClientRegistrationConverter(clients, clock))
                            }
                        }
                    }
            }
            // The registration endpoint brings a resource server for "initial access tokens", which
            // open registration doesn't use. Without a decoder of its own it would pick up the app's
            // Telegram or Google one, so it gets one that accepts nothing.
            .oauth2ResourceServer { resourceServer -> resourceServer.jwt { it.decoder(refuseAllJwts) } }
            .addFilterBefore(
                ClientRegistrationRateLimitFilter(
                    settings.clientRegistrationEndpoint,
                    perIp = InMemoryRateLimiter(properties.registrationsPerIpPerHour, Duration.ofHours(1).toMillis()),
                    overall = InMemoryRateLimiter(properties.registrationsPerDay, Duration.ofDays(1).toMillis()),
                ),
                AuthorizationFilter::class.java,
            )
            // After the session is known, and ahead of the library's authorization filter.
            .addFilterAfter(
                DocumentClientFilter(
                    settings.authorizationEndpoint,
                    clients,
                    signIn,
                    perIp = InMemoryRateLimiter(properties.newDocumentClientsPerIpPerHour, Duration.ofHours(1).toMillis()),
                    overall = InMemoryRateLimiter(properties.newDocumentClientsPerDay, Duration.ofDays(1).toMillis()),
                ),
                SecurityContextHolderFilter::class.java,
            )
            .authorizeHttpRequests {
                // Introspection is for resource servers holding client credentials; ours is this app.
                it.requestMatchers(settings.tokenIntrospectionEndpoint).denyAll()
                it.requestMatchers(settings.clientRegistrationEndpoint).permitAll()
                it.anyRequest().authenticated()
            }
            .cors { it.configurationSource(crossOriginClients(crossOriginPaths)) }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.NEVER) }
            .csrf { it.disable() }
            // Spring Security's default `Cache-Control: no-store` stays on: RFC 6749 requires it on
            // token responses, and Nginx sets nothing on these paths.
            // Signed out at the authorization endpoint: to the SPA's sign-in, and back here after.
            .exceptionHandling { it.authenticationEntryPoint(signIn) }
        return http.build()
    }

    /**
     * Browser-based clients (MCP Inspector's web UI, for one) read the metadata, register, and
     * exchange codes from their own origin. Those endpoints take no cookie, so any origin may call
     * them, without credentials. Not the authorization endpoint: that's a page the browser navigates to.
     */
    private fun crossOriginClients(paths: Set<String>): CorsConfigurationSource =
        CorsConfigurationSource { request ->
            if (request.requestURI !in paths) return@CorsConfigurationSource null
            CorsConfiguration().apply {
                allowedOrigins = listOf("*")
                allowedMethods = listOf("GET", "POST")
                allowedHeaders = listOf("Content-Type", "Authorization", "MCP-Protocol-Version")
            }
        }

    companion object {
        /** The protected resource these tokens are for. */
        const val MCP_PATH = "/mcp"

        /** RFC 8414's well-known path for an issuer with no path component. */
        const val AUTHORIZATION_SERVER_METADATA_PATH = "/.well-known/oauth-authorization-server"

        private val refuseAllJwts = JwtDecoder { throw BadJwtException("Initial access tokens are not used") }
    }
}
