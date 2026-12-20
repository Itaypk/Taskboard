package dev.itayp.tasker.notification

import dev.itayp.tasker.channel.ChannelMessage
import dev.itayp.tasker.channel.ChannelType
import dev.itayp.tasker.channel.ConversationChannel
import dev.itayp.tasker.channel.HtmlMessageFormatter
import dev.itayp.tasker.crypto.BoardCryptoService
import dev.itayp.tasker.jpa.OneOffEventEntity
import dev.itayp.tasker.notification.ReminderDeliveryResolver.ReminderContext
import dev.itayp.tasker.repository.OneOffEventRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.context.support.StaticMessageSource
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

@ExtendWith(MockitoExtension::class)
class OneOffEventReminderDispatcherTest {

    @Mock lateinit var repository: OneOffEventRepository
    @Mock lateinit var deliveryResolver: ReminderDeliveryResolver
    @Mock lateinit var boardCrypto: BoardCryptoService

    private val messageSource = StaticMessageSource().apply {
        addMessage("notification.event_reminder", Locale.ENGLISH, "Reminder: \"{0}\" starts at {1}")
        addMessage("notification.event_reminder.location", Locale.ENGLISH, "Reminder: \"{0}\" starts at {1} @ {2}")
    }
    private val meterRegistry = SimpleMeterRegistry()
    private val now: Instant = Instant.parse("2026-05-13T09:50:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val dispatcher by lazy {
        OneOffEventReminderDispatcher(repository, deliveryResolver, boardCrypto, messageSource, meterRegistry, clock)
    }

    private val userId: UUID = UUID.randomUUID()
    private val boardId: UUID = UUID.randomUUID()
    private val eventId: UUID = UUID.randomUUID()
    private val titleBytes = byteArrayOf(1)
    private val locationBytes = byteArrayOf(2)

    private fun event(
        startsAt: Instant = Instant.parse("2026-05-13T10:00:00Z"),
        createdAt: Instant = Instant.parse("2026-05-12T08:00:00Z"),
        withLocation: Boolean = false,
    ) = OneOffEventEntity().apply {
        id = eventId
        this.userId = this@OneOffEventReminderDispatcherTest.userId
        this.boardId = this@OneOffEventReminderDispatcherTest.boardId
        title = titleBytes
        location = if (withLocation) locationBytes else null
        this.startsAt = startsAt
        endsAt = startsAt.plusSeconds(3600)
        icalUid = "uid"
        this.createdAt = createdAt
    }.also { whenever(repository.findById(eventId)).thenReturn(Optional.of(it)) }

    private fun mockChannel(): ConversationChannel {
        val channel = mock<ConversationChannel>()
        Mockito.lenient().`when`(channel.formatter).thenReturn(HtmlMessageFormatter)
        Mockito.lenient().`when`(channel.type).thenReturn(ChannelType.TELEGRAM)
        return channel
    }

    private fun eligible(channel: ConversationChannel) {
        whenever(deliveryResolver.resolve(userId))
            .thenReturn(ReminderContext(channel, Locale.ENGLISH, ZoneId.of("Asia/Jerusalem"), aiEnhanced = true))
        whenever(boardCrypto.decrypt(eq(boardId), any())).thenAnswer { inv ->
            when (inv.getArgument<ByteArray?>(1)) {
                titleBytes -> "Dentist <Cohen>"
                locationBytes -> "Herzl 1"
                else -> null
            }
        }
    }

    private fun counter(outcome: String, channel: String) = meterRegistry
        .counter(
            "tasker.notification.sent",
            "type", "event_reminder", "channel", channel, "outcome", outcome, "content", "static",
        )
        .count()

    private fun sentText(channel: ConversationChannel): String {
        val sent = argumentCaptor<ChannelMessage>()
        verify(channel).send(sent.capture())
        return (sent.firstValue as ChannelMessage.Text).text
    }

    @Test
    fun `sends the title and local start time, escaped, and stamps the event`() {
        val entity = event()
        val channel = mockChannel()
        eligible(channel)

        dispatcher.remind(eventId)

        assertEquals("Reminder: \"Dentist &lt;Cohen&gt;\" starts at 1:00 PM", sentText(channel).replace('\u202F', ' '))
        assertEquals(now, entity.reminderHandledAt)
        verify(repository).save(entity)
        assertEquals(1.0, counter("success", "telegram"))
    }

    @Test
    fun `adds the location when there is one`() {
        event(withLocation = true)
        val channel = mockChannel()
        eligible(channel)

        dispatcher.remind(eventId)

        assertEquals(
            "Reminder: \"Dentist &lt;Cohen&gt;\" starts at 1:00 PM @ Herzl 1",
            sentText(channel).replace('\u202F', ' '),
        )
    }

    @Test
    fun `skips an event created inside the reminder window`() {
        val entity = event(createdAt = Instant.parse("2026-05-13T09:48:00Z"))

        dispatcher.remind(eventId)

        assertEquals(now, entity.reminderHandledAt)
        verify(deliveryResolver, never()).resolve(any())
        assertEquals(1.0, counter("skipped", "none"))
    }

    @Test
    fun `skips an event that already started`() {
        val entity = event(startsAt = Instant.parse("2026-05-13T09:45:00Z"))

        dispatcher.remind(eventId)

        assertEquals(now, entity.reminderHandledAt)
        verify(deliveryResolver, never()).resolve(any())
    }

    @Test
    fun `skips when the user can't be reminded`() {
        val entity = event()
        whenever(deliveryResolver.resolve(userId)).thenReturn(null)

        dispatcher.remind(eventId)

        assertEquals(now, entity.reminderHandledAt)
        assertEquals(1.0, counter("skipped", "none"))
    }

    @Test
    fun `ignores an event already handled or cancelled`() {
        event().reminderHandledAt = Instant.parse("2026-05-13T09:46:00Z")
        dispatcher.remind(eventId)

        event().cancelledAt = Instant.parse("2026-05-13T09:00:00Z")
        dispatcher.remind(eventId)

        verify(deliveryResolver, never()).resolve(any())
        verify(repository, never()).save(any())
    }

    @Test
    fun `a failed send leaves the event for the next poll`() {
        val entity = event()
        val channel = mockChannel()
        eligible(channel)
        doThrow(RuntimeException("telegram down")).whenever(channel).send(any())

        dispatcher.remind(eventId)

        assertNull(entity.reminderHandledAt)
        verify(repository, never()).save(any())
        assertEquals(1.0, counter("failure", "telegram"))
    }
}
