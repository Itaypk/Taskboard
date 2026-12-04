package dev.itayp.tasker.security

/**
 * How a session was signed in. Stamped on the session by [SessionAuthenticator] and reported by
 * `GET /api/auth/me`, so the SPA can remember it and, when the session later ends on its own,
 * offer that method first ("Sign in again"). [wire] is the value the SPA sees.
 */
enum class LoginMethod(val wire: String) {
    TELEGRAM("telegram"),
    GOOGLE("google"),
    EMAIL("email"),
    PASSWORD("password"),
    DEMO("demo"),
    DEV("dev"),
    ;

    companion object {
        fun fromWire(value: String?): LoginMethod? = entries.firstOrNull { it.wire == value }
    }
}
