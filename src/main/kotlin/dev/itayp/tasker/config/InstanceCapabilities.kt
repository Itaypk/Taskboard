package dev.itayp.tasker.config

import dev.itayp.tasker.channel.email.EmailProperties
import dev.itayp.tasker.channel.telegram.OnTelegramBotCondition
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component
import java.net.InetAddress
import java.net.URI

/**
 * What this instance can deliver, independent of any user: whether it has a Telegram bot, sends
 * email, and is reachable from outside the machine it runs on. Settings hides what an instance
 * can't do (the user has no way to fix it) and the matching endpoints refuse it, so a self-hosted
 * instance without some integration doesn't offer it as if it worked.
 */
@Component
class InstanceCapabilities(
    private val emailProperties: EmailProperties,
    private val appProperties: AppProperties,
    private val environment: Environment,
) {
    /** The bot runs, so reminders and digests can go out on Telegram. Linking an account is a login matter ([dev.itayp.tasker.service.LoginMethods]). */
    val telegramBot: Boolean get() = OnTelegramBotCondition.isTelegramBotEnabled { environment.getProperty(it) }

    /** Email is configured: verification links, calendar invitations and email digests can be sent. */
    val email: Boolean get() = emailProperties.enabled

    /**
     * A calendar subscription needs an address that calendar services can poll, which a loopback base
     * URL (the single-jar default, `http://localhost:8080`) never is. LAN addresses stay allowed: a
     * calendar app on the same network can reach them.
     */
    val calendarFeed: Boolean get() = !isLoopback(appProperties.baseUrl)

    companion object {
        fun isLoopback(baseUrl: String): Boolean {
            val host = runCatching { URI(baseUrl).host }.getOrNull()?.lowercase()?.removeSurrounding("[", "]")
                ?: return true
            if (host == "localhost" || host.endsWith(".localhost")) return true
            // Only literals; a name is never resolved here (no DNS lookup on a config check).
            val literal = runCatching { InetAddress.ofLiteral(host) }.getOrNull() ?: return false
            return literal.isLoopbackAddress || literal.isAnyLocalAddress
        }
    }
}
