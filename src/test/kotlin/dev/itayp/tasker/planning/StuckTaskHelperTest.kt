package dev.itayp.tasker.planning

import dev.itayp.tasker.calendar.CalendarDelivery
import dev.itayp.tasker.channel.ChannelInbound
import dev.itayp.tasker.channel.HtmlMessageFormatter
import dev.itayp.tasker.model.BacklogTask
import dev.itayp.tasker.model.BacklogTaskCategory
import dev.itayp.tasker.model.CategoryColor
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.model.UserSettings
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.UserSettingsService
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.context.support.StaticMessageSource
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StuckTaskHelperTest {

    private val userId = UUID.randomUUID()
    private val now = Instant.parse("2026-12-14T08:00:00Z")
    private val today = LocalDate.parse("2026-12-14")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val plannerTaskSelector: PlannerTaskSelector = mock()
    private val userSettingsService: UserSettingsService = mock()
    private val backlogTaskService: BacklogTaskService = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val messageSource = StaticMessageSource().apply { setUseCodeAsDefaultMessage(true) }

    private val helper = StuckTaskHelper(
        plannerTaskSelector, userSettingsService, backlogTaskService, messageSource, meterRegistry, clock,
    )

    private val task = BacklogTask(
        id = UUID.randomUUID(),
        boardId = UUID.randomUUID(),
        assigneeUserId = null,
        title = "Clean the garage",
        description = "Mostly boxes",
        url = null,
        priority = null,
        deadline = null,
        estimatedMinutes = null,
        status = TaskStatus.TODO,
        category = BacklogTaskCategory(UUID.randomUUID(), UUID.randomUUID(), "Home", CategoryColor.SKY),
        tags = emptySet(),
        sortKey = "a",
        createdAt = Instant.parse("2026-09-01T10:00:00Z"),
        updatedAt = null,
        rescheduleCount = 1,
        lastScheduledInSessionId = null,
        relevantFrom = null,
        declineCount = 4,
    )

    @BeforeEach
    fun stub() {
        stubSettings(enabled = true)
        whenever(userSettingsService.getLocale(userId)).thenReturn(Locale.ENGLISH)
        whenever(plannerTaskSelector.findStuckTask(eq(userId), eq(today), eq(StuckTaskHelper.THRESHOLD), any()))
            .thenReturn(task)
    }

    private fun stubSettings(enabled: Boolean) {
        whenever(userSettingsService.getOrCreate(userId)).thenReturn(
            UserSettings(
                userId = userId, displayName = null, contextBlock = null, timeZone = "UTC",
                preferredLanguage = "en", calendarDelivery = CalendarDelivery.NONE, gender = null,
                agentDescription = null, planningCron = null, weekStartDay = "MONDAY", autoArchiveDays = null,
                taskHelperEnabled = enabled,
            ),
        )
    }

    private fun offer(capacity: String? = "normal", unfinished: List<UnfinishedPlannedTask> = emptyList()) =
        helper.offer(userId, today, capacity, unfinished, HtmlMessageFormatter)

    private fun count(outcome: String) = meterRegistry.counter(StuckTaskHelper.METRIC, "outcome", outcome).count()

    @Test
    fun `offers the stuck task and starts both cooldowns`() {
        val state = assertNotNull(offer())

        assertEquals(task.id, state.task.taskId)
        assertEquals(StuckSignal.DECLINED, state.task.signal)
        assertEquals(4, state.task.count)
        assertEquals("planning.helper.offer.declined", state.message.prompt)
        assertEquals(listOf("look", "keep", "archive"), state.message.options.map { it.id })
        verify(userSettingsService).markTaskHelperOffered(userId, now)
        verify(backlogTaskService).recordHelperOffered(userId, task.id, now)
        verify(plannerTaskSelector).findStuckTask(userId, today, StuckTaskHelper.THRESHOLD, now.minus(StuckTaskHelper.TASK_COOLDOWN))
        assertEquals(1.0, count("offered"))
    }

    @Test
    fun `a task from last week's plan can be marked done from the offer`() {
        val state = assertNotNull(offer(unfinished = listOf(UnfinishedPlannedTask(task.id, task.title))))

        assertTrue(state.task.inReconcile)
        assertEquals(listOf("look", "done", "keep", "archive"), state.message.options.map { it.id })

        val reply = helper.answer(userId, state, ChannelInbound.Selection("done"), HtmlMessageFormatter)

        assertIs<HelperOutcome.Done>(assertIs<HelperReply.Finished>(reply).outcome)
        verify(backlogTaskService).markDone(userId, task.id)
    }

    @Test
    fun `stays quiet on heavy and skipped weeks, when turned off, and within a month of the last offer`() {
        assertNull(offer(capacity = "heavy"))
        assertNull(offer(capacity = "skip"))

        stubSettings(enabled = false)
        assertNull(offer())

        stubSettings(enabled = true)
        whenever(userSettingsService.taskHelperLastOfferedAt(userId)).thenReturn(now.minus(Duration.ofDays(29)))
        assertNull(offer())

        verifyNoInteractions(plannerTaskSelector)
        verify(userSettingsService, never()).markTaskHelperOffered(any(), any())
    }

    @Test
    fun `a typed capacity answer still gets the helper, and a month later it comes back`() {
        whenever(userSettingsService.taskHelperLastOfferedAt(userId)).thenReturn(now.minus(Duration.ofDays(31)))

        assertNotNull(offer(capacity = null))
    }

    @Test
    fun `looking at it asks what's in the way, and too big ends with the planner`() {
        val state = assertNotNull(offer())

        val diagnosis = assertIs<HelperReply.Next>(helper.answer(userId, state, ChannelInbound.Selection("look"), HtmlMessageFormatter)).state
        assertEquals(HelperStep.DIAGNOSIS, diagnosis.step)
        assertEquals(
            listOf("too_big", "not_yet", "dreading", "not_important", "busy"),
            diagnosis.message.options.map { it.id },
        )

        val done = assertIs<HelperReply.Finished>(helper.answer(userId, diagnosis, ChannelInbound.Selection("too_big"), HtmlMessageFormatter))
        assertIs<HelperOutcome.TooBig>(done.outcome)
        assertEquals(1.0, count("too_big"))
    }

    @Test
    fun `can't do it yet sets the start date and confirms it`() {
        val state = assertNotNull(offer())
        val diagnosis = assertIs<HelperReply.Next>(helper.answer(userId, state, ChannelInbound.Selection("look"), HtmlMessageFormatter)).state
        val later = assertIs<HelperReply.Next>(helper.answer(userId, diagnosis, ChannelInbound.Selection("not_yet"), HtmlMessageFormatter)).state
        assertEquals(HelperStep.START_LATER, later.step)

        val done = assertIs<HelperReply.Finished>(helper.answer(userId, later, ChannelInbound.Selection("two_weeks"), HtmlMessageFormatter))

        assertEquals(LocalDate.parse("2026-12-28"), assertIs<HelperOutcome.StartsLater>(done.outcome).date)
        assertEquals("planning.helper.later.ack", done.ack)
        verify(backlogTaskService).startLater(userId, task.id, LocalDate.parse("2026-12-28"))
    }

    @Test
    fun `not important can keep the task but stop suggesting it`() {
        val state = assertNotNull(offer())
        val diagnosis = assertIs<HelperReply.Next>(helper.answer(userId, state, ChannelInbound.Selection("look"), HtmlMessageFormatter)).state
        val letGo = assertIs<HelperReply.Next>(helper.answer(userId, diagnosis, ChannelInbound.Selection("not_important"), HtmlMessageFormatter)).state

        val done = assertIs<HelperReply.Finished>(helper.answer(userId, letGo, ChannelInbound.Selection("hide"), HtmlMessageFormatter))

        assertIs<HelperOutcome.StoppedSuggesting>(done.outcome)
        verify(backlogTaskService).hideFromAssistant(userId, task.id)
        verify(backlogTaskService, never()).archive(any(), any())
    }

    @Test
    fun `typed words at any step go to the planner as they are`() {
        val state = assertNotNull(offer())

        val done = assertIs<HelperReply.Finished>(
            helper.answer(userId, state, ChannelInbound.Text("my brother has the ladder"), HtmlMessageFormatter),
        )

        assertEquals("my brother has the ladder", assertIs<HelperOutcome.InOwnWords>(done.outcome).words)
    }

    @Test
    fun `keep it as is changes nothing`() {
        val state = assertNotNull(offer())

        val done = assertIs<HelperReply.Finished>(helper.answer(userId, state, ChannelInbound.Selection("keep"), HtmlMessageFormatter))

        assertIs<HelperOutcome.KeptAsIs>(done.outcome)
        verify(backlogTaskService, never()).archive(any(), any())
        assertEquals(1.0, count("kept"))
    }
}
