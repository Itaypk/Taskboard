package dev.itayp.tasker.mcp.oauth

import dev.itayp.tasker.repository.OAuthGrantRepository
import dev.itayp.tasker.repository.OAuthTokenRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration

/**
 * Deletes what no flow can use any more: consent states, codes and access tokens a day past their
 * expiry, and grants a week after they were revoked or lapsed, or a day after they were started and
 * never finished. Refresh tokens go with their grant, since the rotated-out ones detect replays.
 */
@Component
@ConditionalOnBooleanProperty("tasker.mcp.oauth.enabled")
class McpOAuthCleanupTask(
    private val grants: OAuthGrantRepository,
    private val tokens: OAuthTokenRepository,
    private val clock: Clock,
) {

    @Scheduled(cron = "0 40 3 * * *")
    @Transactional
    fun cleanUp() {
        val now = clock.instant()
        val tokensDeleted = tokens.deleteExpiredShortLived(now.minus(Duration.ofDays(1)))
        val ended = grants.findEnded(before = now.minus(Duration.ofDays(7)), pendingBefore = now.minus(Duration.ofDays(1)))
        ended.chunked(500).forEach { batch ->
            tokens.deleteAllForGrants(batch)
            grants.deleteAllByIdInBatch(batch)
        }
        if (tokensDeleted > 0 || ended.isNotEmpty()) {
            logger.info("OAuth cleanup: deleted {} expired tokens and {} ended grants", tokensDeleted, ended.size)
        }
    }

    companion object {
        private val logger = LoggerFactory.getLogger(McpOAuthCleanupTask::class.java)
    }
}
