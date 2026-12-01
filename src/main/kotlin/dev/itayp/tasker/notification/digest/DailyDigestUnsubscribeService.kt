package dev.itayp.tasker.notification.digest

import dev.itayp.tasker.service.UserSettingsService
import dev.itayp.tasker.util.CapabilityTokens
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration

/**
 * Turns the daily digest off from an emailed digest's unsubscribe token (#426), without signing in.
 * The token is that email's own: its hash sits on the digest's row, so any digest email still
 * within [TOKEN_LIFETIME] works, and a token can only ever switch the digest off.
 */
@Service
class DailyDigestUnsubscribeService(
    private val repository: DailyDigestRepository,
    private val userSettingsService: UserSettingsService,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(DailyDigestUnsubscribeService::class.java)

    /** True when the token was valid (the digest is now off, or already was). */
    @Transactional
    fun unsubscribe(token: String): Boolean {
        // Failures log at DEBUG, never with the token itself: it's a credential.
        if (token.isBlank() || token.length > MAX_TOKEN_LENGTH) {
            log.debug("Digest unsubscribe refused: malformed token (length {})", token.length)
            return false
        }
        val digest = repository.findByUnsubscribeTokenHash(CapabilityTokens.hash(token)) ?: run {
            log.debug("Digest unsubscribe refused: unknown token")
            return false
        }
        val sentAt = digest.sentAt
        val userId = digest.userId
        if (sentAt == null || userId == null) {
            log.debug("Digest unsubscribe refused: digest {} has no sender or send time", digest.id)
            return false
        }
        if (sentAt.plus(TOKEN_LIFETIME).isBefore(clock.instant())) {
            log.debug("Digest unsubscribe refused: expired token for digest {} (user {})", digest.id, userId)
            return false
        }
        userSettingsService.disableDailyDigest(userId)
        log.info("Daily digest turned off from email for user {} (digest {})", userId, digest.id)
        return true
    }

    companion object {
        /** Long enough for an old email in the inbox, short enough that a forwarded one stops working. */
        val TOKEN_LIFETIME: Duration = Duration.ofDays(90)

        private const val MAX_TOKEN_LENGTH = 128
    }
}
