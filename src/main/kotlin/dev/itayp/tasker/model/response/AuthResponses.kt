package dev.itayp.tasker.model.response

import dev.itayp.tasker.crypto.UserCryptoService
import dev.itayp.tasker.jpa.UserEntity
import dev.itayp.tasker.security.LoginMethod

data class MeResponse(
    val id: String,
    val telegramId: Long?,
    val telegramUsername: String?,
    val telegramFirstName: String?,
    val telegramPhotoUrl: String?,
    /**
     * Whether the bot can message this user unprompted. False for a linked Telegram account whose
     * chat was never opened (or was blocked) — the SPA shows an "open the chat to finish" step.
     */
    val telegramChatReady: Boolean,
    val email: String?,
    /** False while the account has no login identity yet — the SPA shows a "save your account" nudge. */
    val claimed: Boolean,
    /** Stored UI-language preference tag (e.g. `en-US`, `he`). Lets the SPA set its i18n locale on
     * boot without a second settings fetch (docs/I18N.md, D3). */
    val preferredLanguage: String,
    /**
     * How this session was signed in ([LoginMethod.wire]), or null for a session from before this
     * was recorded. The SPA remembers it to offer the same method again once the session ends.
     */
    val loginMethod: String? = null,
)

/** One linked login method for the "connected accounts" settings screen. Provider-agnostic. */
data class LinkedIdentityResponse(
    val provider: String,
    val linkedAt: String?,
    val lastLoginAt: String?,
)

/**
 * One active session for the "active sessions" settings screen. Carries no session identifier:
 * revocation is all-or-others, so the UI never needs one, and handing session ids to a browser
 * that might itself be the attacker's buys nothing.
 */
data class ActiveSessionResponse(
    /** True for the session making this request — the UI marks it and it survives revoke-others. */
    val current: Boolean,
    /** Coarse label such as "Chrome on macOS"; null for sessions created before this was recorded. */
    val device: String?,
    val ipAddress: String?,
    val signedInAt: String,
    val lastActiveAt: String,
)

/** Result of "sign out everywhere else". */
data class RevokeSessionsResponse(val revoked: Int)

fun UserEntity.toMeResponse(
    crypto: UserCryptoService,
    preferredLanguage: String,
    loginMethod: LoginMethod? = null,
): MeResponse {
    val ownerId = id ?: error("UserEntity must have an id")
    return MeResponse(
        id = ownerId.toString(),
        telegramId = telegramId,
        telegramUsername = telegramUsername,
        telegramFirstName = crypto.decrypt(ownerId, telegramFirstName),
        telegramPhotoUrl = telegramPhotoUrl,
        telegramChatReady = telegramId != null && telegramChatReadyAt != null,
        email = crypto.decrypt(ownerId, email),
        claimed = claimed,
        preferredLanguage = preferredLanguage,
        loginMethod = loginMethod?.wire,
    )
}

/**
 * The messaging bot's @username, for the "open the chat" step the SPA shows after a Telegram link.
 * Null when no bot is configured, which the UI reads as "there is no chat to send anyone to".
 */
data class TelegramBotResponse(val username: String?)
