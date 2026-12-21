package dev.itayp.tasker.config

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.core.annotation.Order
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.userdetails.User
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.provisioning.InMemoryUserDetailsManager
import dev.itayp.tasker.security.ApiTokenAuthenticationFilter
import dev.itayp.tasker.security.ExternalScopeDeniedHandler
import dev.itayp.tasker.mcp.oauth.McpBearerChallengeEntryPoint
import dev.itayp.tasker.mcp.oauth.OAuthAccessTokenResolver
import dev.itayp.tasker.service.ApiTokenService
import org.springframework.beans.factory.ObjectProvider
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.HttpStatusEntryPoint
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler
import org.springframework.security.web.csrf.*
import org.springframework.util.StringUtils
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.CorsConfigurationSource
import java.util.function.Supplier

@Configuration
@EnableWebSecurity
@EnableConfigurationProperties(PrometheusAuthProperties::class, AppProperties::class)
class SecurityConfiguration(
    private val prometheusAuthProperties: PrometheusAuthProperties,
    private val appProperties: AppProperties,
    private val environment: Environment,
) {

    // Dev-only chain for the H2 console. Disables CSP, CSRF, and frame restrictions
    // because the H2 web app uses inline scripts and same-origin frames.
    @Bean
    @Order(0)
    @Profile("dev")
    fun h2ConsoleFilterChain(http: HttpSecurity): SecurityFilterChain {
        http {
            securityMatcher("/h2-console/**")
            authorizeHttpRequests {
                authorize(anyRequest, permitAll)
            }
            csrf { disable() }
            headers {
                frameOptions { disable() }
                contentSecurityPolicy { policyDirectives = "frame-ancestors 'self'" }
            }
        }
        return http.build()
    }

    @Bean
    @Order(1)
    fun prometheusFilterChain(http: HttpSecurity): SecurityFilterChain {
        http {
            securityMatcher("/actuator/prometheus")
            authorizeHttpRequests {
                if (prometheusAuthProperties.configured) {
                    authorize(anyRequest, hasRole("PROMETHEUS"))
                } else {
                    // No credentials configured: nobody can scrape, not even with a guessed login.
                    authorize(anyRequest, denyAll)
                }
            }
            httpBasic {}
            sessionManagement {
                sessionCreationPolicy = SessionCreationPolicy.STATELESS
            }
            csrf { disable() }
        }
        return http.build()
    }

    /**
     * External API: long-lived bearer tokens instead of a session cookie. Modelled on
     * [prometheusFilterChain] — the other stateless chain — but authenticating against the
     * `api_token` table via [ApiTokenAuthenticationFilter].
     *
     * Deliberately a separate path prefix rather than token auth bolted onto the session chain,
     * so a leaked token's blast radius stops at task content: it cannot reach account deletion,
     * settings, planning, board administration, or minting further tokens (which lives on the
     * session chain at `/api/v1/api-tokens`).
     *
     * A browser `SESSION` cookie cannot authenticate here: `SessionCreationPolicy.STATELESS`
     * makes the chain's context repository a `RequestAttributeSecurityContextRepository`, which
     * never consults the HTTP session — the bearer token is the only accepted credential. (This
     * is the same mechanism [prometheusFilterChain] relies on.) The converse holds for free: the
     * token filter is registered on this chain only, so a token is worthless against
     * the `/api/v1` chain. `ExternalApiSecurityIntegrationTest` pins both directions.
     *
     * No CORS configuration: this is a server-to-server surface and browsers have no business
     * calling it cross-origin.
     */
    @Bean
    @Order(2)
    fun externalApiFilterChain(
        http: HttpSecurity,
        apiTokenServices: ObjectProvider<ApiTokenService>,
        oauthTokens: ObjectProvider<OAuthAccessTokenResolver>,
    ): SecurityFilterChain {
        // The service is optional purely so `@WebMvcTest` slices keep working: they `@Import` this
        // class but have no service layer, and a hard dependency would fail every slice's context.
        // Without it the chain still matches and simply accepts no credential — the right default
        // for slices, which never call this API. The running application always has the `@Service`,
        // and `ExternalApiSecurityIntegrationTest` covers the real wiring.
        // The OAuth resolver exists only while MCP OAuth is on (`McpOAuthConfiguration`).
        val oauthResolver = oauthTokens.getIfAvailable()
        val tokenFilter = apiTokenServices.getIfAvailable()?.let { ApiTokenAuthenticationFilter(it, oauthResolver) }
        http {
            securityMatcher("/api/external/**", "/mcp")
            authorizeHttpRequests {
                // The MCP endpoint (#257) needs any valid token: it is one URL for every tool, so
                // each tool's scope is checked where the call is dispatched (`McpToolExecutor`).
                authorize("/mcp", hasAuthority(ApiTokenAuthenticationFilter.EXTERNAL_READ))
                // Reads need any valid token. A mutation that reaches the user's calendar (writing a
                // plan, cancelling an event) needs a plan-scoped one; every other mutation, write.
                authorize(HttpMethod.GET, "/api/external/**", hasAuthority(ApiTokenAuthenticationFilter.EXTERNAL_READ))
                authorize("/api/external/v1/plans/**", hasAuthority(ApiTokenAuthenticationFilter.EXTERNAL_PLAN))
                authorize("/api/external/v1/events/**", hasAuthority(ApiTokenAuthenticationFilter.EXTERNAL_PLAN))
                authorize(anyRequest, hasAuthority(ApiTokenAuthenticationFilter.EXTERNAL_WRITE))
            }
            if (tokenFilter != null) addFilterBefore<UsernamePasswordAuthenticationFilter>(tokenFilter)
            sessionManagement {
                sessionCreationPolicy = SessionCreationPolicy.STATELESS
            }
            // No cookie is involved, so there is no CSRF vector to defend against.
            csrf { disable() }
            headers {
                cacheControl { disable() }
            }
            exceptionHandling {
                authenticationEntryPoint = if (oauthResolver != null) {
                    McpBearerChallengeEntryPoint(appProperties.baseUrl)
                } else {
                    HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)
                }
                accessDeniedHandler = ExternalScopeDeniedHandler()
            }
        }
        return http.build()
    }

    /**
     * The MTA's inbound-mail delivery (`InboundMailController`). Server-to-server on loopback: no
     * session, no CSRF (there is no cookie to ride), and authorization is the shared delivery
     * token, checked in the controller in constant time. The hosted instance's Nginx also answers
     * `/internal/` with 404 (`internal_paths` in the ops repo), so this is never reachable from
     * outside there; a self-hosted proxy should do the same.
     */
    @Bean
    @Order(3)
    fun internalFilterChain(http: HttpSecurity): SecurityFilterChain {
        http {
            securityMatcher("/internal/inbound-mail")
            authorizeHttpRequests {
                authorize(anyRequest, permitAll)
            }
            sessionManagement {
                sessionCreationPolicy = SessionCreationPolicy.STATELESS
            }
            csrf { disable() }
            headers {
                cacheControl { disable() }
            }
        }
        return http.build()
    }

    /**
     * The calendar subscription feed (`CalendarFeedController`, GitHub issue #346). Calendar apps
     * can't send a session, so the secret token in the path is the authentication, checked in the
     * controller. Stateless, so a poll never creates a session or sets a cookie; no CSRF (nothing
     * here mutates on behalf of a cookie).
     */
    @Bean
    @Order(4)
    fun calendarFeedFilterChain(http: HttpSecurity): SecurityFilterChain {
        http {
            securityMatcher("/calendar/**")
            authorizeHttpRequests {
                authorize(HttpMethod.GET, "/calendar/*", permitAll)
                authorize(HttpMethod.HEAD, "/calendar/*", permitAll)
                authorize(anyRequest, denyAll)
            }
            sessionManagement {
                sessionCreationPolicy = SessionCreationPolicy.STATELESS
            }
            csrf { disable() }
            headers {
                cacheControl { disable() }
            }
        }
        return http.build()
    }

    /**
     * Inbound chat-platform webhooks (`docs/MESSAGING-CHANNELS.md`, section 2): today only
     * `/webhooks/whatsapp` (`WhatsAppWebhookController`). The provider can't hold a session, so the
     * HMAC signature over the body is the authentication, checked in the controller. Stateless, so
     * a delivery never creates a session or sets a cookie; no CSRF (no cookie to ride). Only the
     * exact methods and paths in use are open; everything else under the prefix is denied.
     */
    @Bean
    @Order(5)
    fun webhookFilterChain(http: HttpSecurity): SecurityFilterChain {
        http {
            securityMatcher("/webhooks/**")
            authorizeHttpRequests {
                authorize(HttpMethod.GET, "/webhooks/whatsapp", permitAll)
                authorize(HttpMethod.POST, "/webhooks/whatsapp", permitAll)
                authorize(anyRequest, denyAll)
            }
            sessionManagement {
                sessionCreationPolicy = SessionCreationPolicy.STATELESS
            }
            csrf { disable() }
            headers {
                cacheControl { disable() }
            }
        }
        return http.build()
    }

    // Order 6 is the MCP OAuth authorization server's chain (`McpOAuthConfiguration`), present
    // only when `tasker.mcp.oauth.enabled` is on.
    @Bean
    @Order(7)
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain {
        http {
            authorizeHttpRequests {
                authorize("/", permitAll)
                authorize("/index.html", permitAll)
                authorize("/robots.txt", permitAll)
                authorize("/sitemap.xml", permitAll)
                authorize("/BingSiteAuth.xml", permitAll)
                // Discovery documents for the external API. Redundant while `anyRequest` below is
                // permitAll, but listed like their neighbours so the intent survives that changing.
                authorize("/llms.txt", permitAll)
                authorize("/.well-known/**", permitAll)
                authorize("/external-api/**", permitAll)
                authorize(HttpMethod.GET, "/mcp/server-card", permitAll)
                authorize("/assets/**", permitAll)
                authorize("/favicon.ico", permitAll)
                authorize("/api/auth/me", permitAll)
                // Telegram OIDC login: the start kicks off the redirect, the callback creates the
                // session — both must be reachable unauthenticated. The link variant
                // (/api/auth/telegram/link/start) is NOT listed, so it stays authenticated.
                authorize("/api/auth/telegram/start", permitAll)
                authorize("/api/auth/telegram/callback", permitAll)
                // Same shape for Google: /api/auth/google/link/start stays authenticated.
                authorize("/api/auth/google/start", permitAll)
                authorize("/api/auth/google/callback", permitAll)
                authorize("/api/auth/dev-login", permitAll)
                authorize("/api/auth/demo-login", permitAll)
                authorize("/api/auth/email", permitAll)
                authorize("/api/auth/email/precheck", permitAll)
                authorize("/api/auth/email/callback", permitAll)
                authorize("/api/auth/password", permitAll)
                authorize("/api/auth/logout", permitAll)
                authorize("/api/v1/settings/email/verify", permitAll)
                // Invitation preview is the side-effect-free accept-screen read; the token is the
                // authorization, so it's reachable unauthenticated. Accept (POST .../accept) is not
                // matched here and falls through to authenticated.
                authorize(HttpMethod.GET, "/api/v1/invitations/*", permitAll)
                // Running commit, probed by the deploy right after a restart (see VersionController).
                authorize(HttpMethod.GET, "/api/version", permitAll)
                // Login options for the anonymous login page (see PublicConfigController).
                authorize(HttpMethod.GET, "/api/public/config", permitAll)
                // The static content pages' text, for the SPA's client-side navigation (see ContentPageController).
                authorize(HttpMethod.GET, "/api/public/content/*", permitAll)
                // Emailed digest unsubscribe (#426): the token in the query is the credential, and
                // mail providers' one-click POST carries no session or CSRF token.
                authorize("/api/digest/unsubscribe", permitAll)
                authorize("/api/**", authenticated)
                authorize("/actuator/health", permitAll)
                authorize("/actuator/health/**", permitAll)
                authorize(anyRequest, permitAll)
            }
            headers {
                // By default Spring Security sets `Cache-Control: no-cache, no-store, max-age=0,
                // must-revalidate` (plus `Pragma: no-cache`) on every response, which would make the
                // hashed Vite assets uncacheable. Disabling the writer here means the app emits no
                // Cache-Control of its own; caching policy is Nginx's, in the `itayp-dev` Ansible repo
                // (`roles/nginx/templates/vhost.conf.j2`, the `spa: true` branch). There is no
                // `addResourceHandlers` override and no `spring.web.resources.cache` config — Nginx
                // does all of it:
                //   /assets/      -> public, max-age=31536000, immutable   (Vite content-hashes the names)
                //   / , /index.html -> no-cache, no-store, must-revalidate (entry points are not hashed)
                //   root-level unhashed assets (the files Vite copies from `tasker-frontend/public/`:
                //   favicons, app icons, og-image.png, manifest.json)
                //                 -> public, max-age=86400
                // Each of those locations sets `proxy_hide_header Cache-Control` first, so whatever the
                // app sends on them is replaced regardless. Everything else — `/api/**`, the discovery
                // documents, robots.txt and sitemap.xml — falls through Nginx's catch-all `location /`,
                // which does not touch Cache-Control. Those responses therefore carry no Cache-Control header
                // at all and are left to browser heuristics. That is an accident of this `disable()`
                // rather than a decision; see `docs/FAST-INITIAL-LOAD.md` (option C) before changing it.
                cacheControl { disable() }
                // All response security headers (CSP, HSTS, X-Frame-Options, X-Content-Type-Options,
                // Referrer-Policy, Permissions-Policy) are owned by Nginx in front of the app — see the
                // `tasks` service `csp` value and security-headers.conf in the itayp-dev Ansible repo.
                // CSP in particular *must* live there: Spring's HeaderWriterFilter never runs on the
                // welcome-page / forwarded index.html responses (`/`, `/settings`, `/terms`, …), so the
                // app layer cannot protect the SPA's HTML document — the response that matters most.
                // Keeping CSP out of the app also avoids emitting a duplicate header behind Nginx.
            }
            cors {
                    val isDev = environment.acceptsProfiles(Profiles.of("dev"))
                    val allowedOrigins = buildList {
                        add(appProperties.baseUrl)
                        if (isDev) {
                            add("http://localhost:63342"); add("http://127.0.0.1:63342")
                            add("http://localhost:5173");  add("http://127.0.0.1:5173")
                        }
                    }
                    configurationSource = CorsConfigurationSource { request ->
                        // CORS is only relevant for the API endpoints, and only when accessed from a browser.
                        if (request.requestURI.startsWith("/api/")) {
                            val config = CorsConfiguration()
                            config.allowedOrigins = allowedOrigins
                            config.allowedMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                            config.allowedHeaders = listOf("Content-Type", "Accept", "X-XSRF-TOKEN", "X-Requested-With")
                            config.allowCredentials = true
                            return@CorsConfigurationSource config
                        }
                        // The MCP Server Card and the protected resource metadata are public metadata that
                        // browser-based clients may read from any origin (the Server Card extension asks for
                        // exactly this policy). No credentials.
                        if (request.requestURI == "/mcp/server-card" ||
                            request.requestURI.startsWith("/.well-known/oauth-protected-resource")
                        ) {
                            val config = CorsConfiguration()
                            config.allowedOrigins = listOf("*")
                            config.allowedMethods = listOf("GET")
                            config.allowedHeaders = listOf("Content-Type", "If-None-Match")
                            config.exposedHeaders = listOf("ETag")
                            return@CorsConfigurationSource config
                        }
                        null
                    }
            }
            csrf {
                csrfTokenRepository = CookieCsrfTokenRepository.withHttpOnlyFalse()
                csrfTokenRequestHandler = SpaCsrfTokenRequestHandler()
                // These endpoints carry their credential in the request body (not in a session-derived
                // cookie), so CSRF protection adds nothing and would break cross-device flows.
                ignoringRequestMatchers(
                    "/api/auth/dev-login", "/api/auth/demo-login",
                    "/api/auth/email", "/api/auth/email/callback", "/api/auth/password",
                    "/api/v1/settings/email/verify",
                    "/api/digest/unsubscribe",
                    "/api/dev/**",
                )
            }
            sessionManagement {
                sessionFixation { newSession() }
                sessionCreationPolicy = SessionCreationPolicy.IF_REQUIRED
            }
            exceptionHandling {
                authenticationEntryPoint = HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)
            }
            logout {
                logoutUrl = "/api/auth/logout"
                logoutSuccessHandler = HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)
                invalidateHttpSession = true
                deleteCookies("SESSION", "XSRF-TOKEN")
            }
        }
        return http.build()
    }

    @Bean
    fun prometheusUserDetailsService(): UserDetailsService {
        if (!prometheusAuthProperties.configured) return InMemoryUserDetailsManager()
        val scraper = User.withUsername(prometheusAuthProperties.username)
            .password("{noop}${prometheusAuthProperties.password}")
            .roles("PROMETHEUS")
            .build()
        return InMemoryUserDetailsManager(scraper)
    }
}

// Forces the deferred CSRF token to load on every request so the XSRF-TOKEN cookie is
// always written (including on GETs). Without this, the cookie is never set and the
// first POST returns 403. See: https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html#csrf-integration-javascript-spa
private class SpaCsrfTokenRequestHandler : CsrfTokenRequestHandler {
    private val plain = CsrfTokenRequestAttributeHandler()
    private val xor = XorCsrfTokenRequestAttributeHandler()

    override fun handle(request: HttpServletRequest, response: HttpServletResponse, csrfToken: Supplier<CsrfToken>) {
        xor.handle(request, response, csrfToken)
        csrfToken.get()
    }

    override fun resolveCsrfTokenValue(request: HttpServletRequest, csrfToken: CsrfToken): String? {
        val headerValue = request.getHeader(csrfToken.headerName)
        return (if (StringUtils.hasText(headerValue)) plain else xor).resolveCsrfTokenValue(request, csrfToken)
    }
}
