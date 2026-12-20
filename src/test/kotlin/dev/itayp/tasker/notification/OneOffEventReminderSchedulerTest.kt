package dev.itayp.tasker.notification

import dev.itayp.tasker.jpa.OneOffEventEntity
import dev.itayp.tasker.repository.OneOffEventRepository
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class OneOffEventReminderSchedulerTest {

    @Mock lateinit var repository: OneOffEventRepository
    @Mock lateinit var dispatcher: OneOffEventReminderDispatcher

    private val now: Instant = Instant.parse("2026-05-13T09:50:00Z")
    private val scheduler by lazy {
        OneOffEventReminderScheduler(repository, dispatcher, Clock.fixed(now, ZoneOffset.UTC))
    }

    @Test
    fun `hands every event starting in the next 15 minutes to the dispatcher, even after one fails`() {
        val first = OneOffEventEntity().apply { id = UUID.randomUUID() }
        val second = OneOffEventEntity().apply { id = UUID.randomUUID() }
        whenever(
            repository.findTop100ByReminderHandledAtIsNullAndCancelledAtIsNullAndStartsAtAfterAndStartsAtLessThanEqualOrderByStartsAtAsc(
                now, Instant.parse("2026-05-13T10:05:00Z"),
            ),
        ).thenReturn(listOf(first, second))
        doThrow(RuntimeException("boom")).whenever(dispatcher).remind(first.id!!)

        scheduler.poll()

        verify(dispatcher).remind(first.id!!)
        verify(dispatcher).remind(second.id!!)
    }
}
