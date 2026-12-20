package dev.itayp.tasker.notification

import dev.itayp.tasker.repository.OneOffEventRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Finds one-off events starting within [LEAD_TIME] whose reminder hasn't been dealt with, and hands
 * each to [OneOffEventReminderDispatcher]. Unlike slot reminders there is no queue table: the event
 * row itself carries `reminder_handled_at`, so creating, cancelling or deploying needs no syncing.
 * A cancelled event simply stops matching.
 *
 * Not transactional, like [NotificationScheduler]: each event is handled in the dispatcher's own
 * transaction, so one failure doesn't hold back the others.
 */
@Component
class OneOffEventReminderScheduler(
    private val repository: OneOffEventRepository,
    private val dispatcher: OneOffEventReminderDispatcher,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(OneOffEventReminderScheduler::class.java)

    @Scheduled(fixedDelay = POLL_INTERVAL_SECONDS, timeUnit = TimeUnit.SECONDS)
    fun poll() {
        val now = clock.instant()
        val due = repository
            .findTop100ByReminderHandledAtIsNullAndCancelledAtIsNullAndStartsAtAfterAndStartsAtLessThanEqualOrderByStartsAtAsc(
                now, now.plus(LEAD_TIME),
            )
        for (event in due) {
            try {
                dispatcher.remind(event.id!!)
            } catch (e: Exception) {
                log.error("Failed to handle reminder for one-off event {}", event.id, e)
            }
        }
    }

    companion object {
        /** Same lead as slot reminders (and the invitations' VALARM). */
        val LEAD_TIME: Duration = Duration.ofMinutes(15)
        private const val POLL_INTERVAL_SECONDS = 60L
    }
}
