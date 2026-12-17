package dev.itayp.tasker.controller

import dev.itayp.nescioquid.telegram.TelegramAuthData
import dev.itayp.nescioquid.telegram.TelegramAuthException
import dev.itayp.nescioquid.telegram.TelegramAuthorizationRequest
import dev.itayp.nescioquid.telegram.TelegramOidcService
import dev.itayp.tasker.config.SecurityConfiguration
import dev.itayp.tasker.jpa.AuthProvider
import dev.itayp.tasker.jpa.UserEntity
import dev.itayp.tasker.metrics.LoginMetrics
import dev.itayp.tasker.metrics.LoginMode
import dev.itayp.tasker.metrics.LoginOutcome
import dev.itayp.tasker.metrics.LoginProvider
import dev.itayp.tasker.security.SessionAuthenticator
import dev.itayp.tasker.security.TaskerPrincipal
import dev.itayp.tasker.service.AccountLinkService
import dev.itayp.tasker.service.LinkResult
import dev.itayp.tasker.service.LocaleNegotiationService
import dev.itayp.tasker.service.RegistrationHints
import dev.itayp.tasker.service.RegistrationHintsResolver
import dev.itayp.tasker.service.UserAuthService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.util.UUID

@WebMvcTest(TelegramOidcController::class)
@Import(SecurityConfiguration::class, LocaleNegotiationService::class, RegistrationHintsResolver::class)
@TestPropertySource(properties = ["tasker.telegram.bot-username=BacklogFyiBot"])
class TelegramOidcControllerTest(@Autowired val mockMvc: MockMvc) {

    @MockitoBean lateinit var telegramOidcService: TelegramOidcService
    @MockitoBean lateinit var userAuthService: UserAuthService
    @MockitoBean lateinit var accountLinkService: AccountLinkService
    @MockitoBean lateinit var sessionAuthenticator: SessionAuthenticator
    @MockitoBean lateinit var loginMetrics: LoginMetrics

    private val userId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    private val auth = UsernamePasswordAuthenticationToken(
        TaskerPrincipal(userId), null, listOf(SimpleGrantedAuthority("ROLE_USER")),
    )

    private val authzUrl = "https://oauth.telegram.org/auth?client_id=1&state=ST"
    private val data = TelegramAuthData(42L, "alice", "Alice", null, Instant.parse("2026-04-21T12:00:00Z"))

    private fun oauthSession(mode: String, state: String = "ST", next: String = "/") = MockHttpSession().apply {
        setAttribute("tgOauthMode", mode)
        setAttribute("tgOauthState", state)
        setAttribute("tgOauthVerifier", "VR")
        setAttribute("tgOauthNext", next)
    }

    private fun configured() {
        whenever(telegramOidcService.isConfigured()).thenReturn(true)
        whenever(telegramOidcService.buildAuthorizationRequest(any()))
            .thenReturn(TelegramAuthorizationRequest(authzUrl, "ST", "VR"))
    }

    @Test
    fun `start redirects to the Telegram authorize url`() {
        configured()
        mockMvc.perform(get("/api/auth/telegram/start"))
            .andExpect(status().isFound)
            .andExpect(redirectedUrl(authzUrl))
    }

    @Test
    fun `start redirects with a notice when Telegram is not configured`() {
        whenever(telegramOidcService.isConfigured()).thenReturn(false)
        mockMvc.perform(get("/api/auth/telegram/start"))
            .andExpect(status().isFound)
            .andExpect(redirectedUrl("/?telegramLogin=unavailable"))
    }

    @Test
    fun `link start requires authentication`() {
        mockMvc.perform(get("/api/auth/telegram/link/start"))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `link start redirects to Telegram for an authenticated user`() {
        configured()
        mockMvc.perform(get("/api/auth/telegram/link/start").with(authentication(auth)))
            .andExpect(status().isFound)
            .andExpect(redirectedUrl(authzUrl))
    }

    @Test
    fun `callback logs the user in and redirects to next`() {
        whenever(telegramOidcService.completeAuthorization(any(), any(), any())).thenReturn(data)
        whenever(userAuthService.loginOrRegisterByTelegram(data))
            .thenReturn(UserEntity().apply { id = userId })

        mockMvc.perform(
            get("/api/auth/telegram/callback").param("code", "CODE").param("state", "ST")
                .session(oauthSession("login", next = "/")),
        )
            .andExpect(status().isFound)
            .andExpect(redirectedUrl("/"))
        verify(loginMetrics).record(LoginProvider.TELEGRAM, LoginOutcome.SUCCESS, LoginMode.LOGIN)
    }

    @Test
    fun `callback counts a failed token exchange or id_token check as an error`() {
        whenever(telegramOidcService.completeAuthorization(any(), any(), any()))
            .thenThrow(TelegramAuthException("Invalid id_token: Malformed Jwk set"))

        mockMvc.perform(
            get("/api/auth/telegram/callback").param("code", "CODE").param("state", "ST")
                .session(oauthSession("login")),
        )
            .andExpect(status().isFound)
            .andExpect(redirectedUrl("/?telegramLogin=failed"))
        verify(loginMetrics).record(LoginProvider.TELEGRAM, LoginOutcome.ERROR, LoginMode.LOGIN)
    }

    @Test
    fun `start keeps a supported language pick and time zone for the callback and drops anything else`() {
        configured()
        val session = MockHttpSession()
        mockMvc.perform(
            get("/api/auth/telegram/start").param("lang", "he").param("tz", "Asia/Jerusalem").session(session),
        )
            .andExpect(status().isFound)
        assertThat(session.getAttribute("tgOauthLanguage")).isEqualTo("he")
        assertThat(session.getAttribute("tgOauthTimeZone")).isEqualTo("Asia/Jerusalem")

        val other = MockHttpSession()
        mockMvc.perform(
            get("/api/auth/telegram/start").param("lang", "xx").param("tz", "Mars/Olympus_Mons").session(other),
        )
            .andExpect(status().isFound)
        assertThat(other.getAttribute("tgOauthLanguage")).isNull()
        assertThat(other.getAttribute("tgOauthTimeZone")).isNull()
    }

    @Test
    fun `callback registers with the language header when no pick was kept, plus the time zone`() {
        whenever(telegramOidcService.completeAuthorization(any(), any(), any())).thenReturn(data)
        whenever(userAuthService.loginOrRegisterByTelegram(data, RegistrationHints(language = "he", timeZone = "Asia/Jerusalem")))
            .thenReturn(UserEntity().apply { id = userId })
        val session = oauthSession("login").apply { setAttribute("tgOauthTimeZone", "Asia/Jerusalem") }

        mockMvc.perform(
            get("/api/auth/telegram/callback").param("code", "CODE").param("state", "ST")
                .header("Accept-Language", "he-IL")
                .session(session),
        )
            .andExpect(status().isFound)
            .andExpect(redirectedUrl("/"))
        assertThat(session.getAttribute("tgOauthTimeZone")).isNull()
    }

    @Test
    fun `callback prefers the language picked before the round-trip over the browser header`() {
        whenever(telegramOidcService.completeAuthorization(any(), any(), any())).thenReturn(data)
        whenever(userAuthService.loginOrRegisterByTelegram(data, RegistrationHints(language = "ru")))
            .thenReturn(UserEntity().apply { id = userId })
        val session = oauthSession("login").apply { setAttribute("tgOauthLanguage", "ru") }

        mockMvc.perform(
            get("/api/auth/telegram/callback").param("code", "CODE").param("state", "ST")
                .header("Accept-Language", "he-IL")
                .session(session),
        )
            .andExpect(status().isFound)
            .andExpect(redirectedUrl("/"))
        assertThat(session.getAttribute("tgOauthLanguage")).isNull()
    }

    @Test
    fun `callback rejects a state mismatch`() {
        mockMvc.perform(
            get("/api/auth/telegram/callback").param("code", "CODE").param("state", "WRONG")
                .session(oauthSession("login")),
        )
            .andExpect(status().isFound)
            .andExpect(redirectedUrl("/?telegramLogin=failed"))
        verify(loginMetrics).record(LoginProvider.TELEGRAM, LoginOutcome.REJECTED, LoginMode.LOGIN)
    }

    @Test
    fun `callback without a stored oauth session sends a signed-out visitor back to the login notice`() {
        mockMvc.perform(get("/api/auth/telegram/callback").param("code", "CODE").param("state", "ST"))
            .andExpect(status().isFound)
            .andExpect(redirectedUrl("/?telegramLogin=failed"))
    }

    /**
     * Seen in production: a signed-in user's callback arrived in a browser context that never ran
     * /link/start (no stored mode or verifier). The login notice on "/" can't render behind the board,
     * so the failure has to land on Settings, where the link notice is shown.
     */
    @Test
    fun `callback without a stored oauth session sends a signed-in user to the link notice`() {
        mockMvc.perform(
            get("/api/auth/telegram/callback").param("code", "CODE").param("state", "ST")
                .with(authentication(auth)),
        )
            .andExpect(status().isFound)
            .andExpect(redirectedUrl("/settings?telegramLink=failed"))
    }

    @Test
    fun `callback links Telegram in link mode`() {
        whenever(telegramOidcService.completeAuthorization(any(), any(), any())).thenReturn(data)
        whenever(accountLinkService.linkTelegram(userId, data)).thenReturn(LinkResult.Success)

        mockMvc.perform(
            get("/api/auth/telegram/callback").param("code", "CODE").param("state", "ST")
                .session(oauthSession("link"))
                .with(authentication(auth)),
        )
            .andExpect(status().isFound)
            .andExpect(redirectedUrl("/settings?telegramLink=success"))
        verify(loginMetrics).record(LoginProvider.TELEGRAM, LoginOutcome.SUCCESS, LoginMode.LINK)
    }

    @Test
    fun `callback surfaces a conflict when Telegram belongs to another account`() {
        whenever(telegramOidcService.completeAuthorization(any(), any(), any())).thenReturn(data)
        whenever(accountLinkService.linkTelegram(userId, data)).thenReturn(LinkResult.ConflictOwnedByAnother)

        mockMvc.perform(
            get("/api/auth/telegram/callback").param("code", "CODE").param("state", "ST")
                .session(oauthSession("link"))
                .with(authentication(auth)),
        )
            .andExpect(status().isFound)
            .andExpect(redirectedUrl("/settings?telegramLink=conflict"))
        verify(loginMetrics).record(LoginProvider.TELEGRAM, LoginOutcome.REJECTED, LoginMode.LINK)
    }

    /**
     * The handle the SPA needs for the post-link "open the chat" step — linking authenticates the
     * account but leaves the bot unable to write until the user opens the chat themselves.
     */
    @Test
    fun `bot exposes the configured username to a signed-in user`() {
        mockMvc.perform(get("/api/auth/telegram/bot").with(authentication(auth)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.username").value("BacklogFyiBot"))
    }

    @Test
    fun `bot requires authentication`() {
        mockMvc.perform(get("/api/auth/telegram/bot"))
            .andExpect(status().isUnauthorized)
    }

    @Test
    fun `a repeated callback after a finished link lands on the success notice, uncounted`() {
        whenever(accountLinkService.hasProvider(userId, AuthProvider.TELEGRAM)).thenReturn(true)

        mockMvc.perform(
            get("/api/auth/telegram/callback").param("code", "CODE").param("state", "ST")
                .session(MockHttpSession()).with(authentication(auth)),
        )
            .andExpect(status().isFound)
            .andExpect(redirectedUrl("/settings?telegramLink=success"))
        verify(telegramOidcService, never()).completeAuthorization(any(), any(), any())
        verifyNoInteractions(loginMetrics)
    }
}
