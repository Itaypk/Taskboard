package dev.itayp.tasker.notification

import dev.itayp.tasker.channel.ChannelMessage
import dev.itayp.tasker.channel.ConversationChannel
import dev.itayp.tasker.crypto.BoardCryptoService
import dev.itayp.tasker.jpa.OneOffEventEntity
import dev.itayp.tasker.notification.ReminderDeliveryResolver.ReminderContext
import dev.itayp.tasker.oneoff.OneOffEvent
import dev.itayp.tasker.oneoff.toDomain
import dev.itayp.tasker.repository.OneOffEventRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.context.MessageSource
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

/**
 * Sends the single "your event starts soon" message for a one-off event. Deliberately simpler than
 * [SlotReminderDispatcher]: static text, no buttons, no AI copy, no snooze. It exists because the
 * subscribed calendar can't carry an alarm (see `CalendarFeedRenderer`), so feed users would
 * otherwise get no heads-up at all; it goes out under every calendar delivery mode, the same as
 * slot reminders, and behind the same gate ([ReminderDeliveryResolver]).
 *
 * Stamps `reminder_handled_at` once the event is dealt with, sent or skipped. A failed send leaves
 * it null, so the next poll retries until the event starts.
 */
@Component
class OneOffEventReminderDispatcher(
    private val repository: OneOffEventRepository,
    private val deliveryResolver: ReminderDeliveryResolver,
    private val boardCrypto: BoardCryptoService,
    private val messageSource: MessageSource,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(OneOffEventReminderDispatcher::class.java)

    @Transactional
    fun remind(eventId: UUID) {
        val entity = repository.findById(eventId).orElse(null) ?: return
        if (entity.reminderHandledAt != null || entity.cancelledAt != null) return

        val now = clock.instant()
        val startsAt = requireNotNull(entity.startsAt)
        if (!now.isBefore(startsAt)) {
            return skip(entity, "already started")
        }
        // Added moments before it starts ("meeting in 10 minutes"): the user just told us, so a
        // reminder right away would be noise.
        if (requireNotNull(entity.createdAt).isAfter(startsAt.minus(OneOffEventReminderScheduler.LEAD_TIME))) {
            return skip(entity, "created inside the reminder window")
        }
        val ctx = deliveryResolver.resolve(requireNotNull(entity.userId))
            ?: return skip(entity, "not eligible")

        val text = render(ctx, entity.toDomain(boardCrypto))
        try {
            ctx.channel.send(ChannelMessage.Text(text))
        } catch (e: Exception) {
            count("failure", ctx.channel)
            log.warn("One-off event reminder for event {} failed; will retry until it starts", eventId, e)
            return
        }
        entity.reminderHandledAt = now
        repository.save(entity)
        count("success", ctx.channel)
        log.info("Delivered one-off event reminder for event {} to user {}", eventId, entity.userId)
    }

    private fun render(ctx: ReminderContext, event: OneOffEvent): String {
        val f = ctx.channel.formatter
        val time = event.startsAt.atZone(ctx.zone)
            .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(ctx.locale))
        val title = f.escape(event.title)
        val location = event.location?.takeIf { it.isNotBlank() }
        return if (location == null) {
            messageSource.getMessage("notification.event_reminder", arrayOf(title, time), ctx.locale)
        } else {
            messageSource.getMessage(
                "notification.event_reminder.location", arrayOf(title, time, f.escape(location)), ctx.locale,
            )
        }
    }

    private fun skip(entity: OneOffEventEntity, reason: String) {
        entity.reminderHandledAt = clock.instant()
        repository.save(entity)
        count("skipped", channel = null)
        log.debug("Skipped one-off event reminder for event {}: {}", entity.id, reason)
    }

    /** [channel] is null when nothing was sent; the tag then reads `none`. */
    private fun count(outcome: String, channel: ConversationChannel?) {
        meterRegistry.counter(
            "tasker.notification.sent",
            "type", "event_reminder",
            "channel", channel?.type?.metricTag ?: "none",
            "outcome", outcome,
            "content", "static",
        ).increment()
    }
}
