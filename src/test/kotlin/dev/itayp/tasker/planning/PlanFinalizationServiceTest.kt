package dev.itayp.tasker.planning

import dev.itayp.tasker.channel.email.EmailProperties
import dev.itayp.tasker.channel.email.invitation.ICalSequence
import dev.itayp.tasker.notification.SlotReminderService
import dev.itayp.tasker.planning.dto.AgreedPlan
import dev.itayp.tasker.planning.dto.AgreedPlanTask
import dev.itayp.tasker.planning.dto.AgreedTimeSlot
import dev.itayp.tasker.service.BacklogTaskService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.Mockito
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@ExtendWith(MockitoExtension::class)
class PlanFinalizationServiceTest {

    @Mock lateinit var planningSessionService: PlanningSessionService
    @Mock lateinit var backlogTaskService: BacklogTaskService
    @Mock lateinit var plannedTaskService: PlannedTaskService
    @Mock lateinit var planInviteDispatcher: PlanInviteDispatcher
    @Mock lateinit var inviteDeliveryResolver: InviteDeliveryResolver
    @Mock lateinit var planWatermarkService: PlanWatermarkService
    @Mock lateinit var slotReminderService: SlotReminderService

    private val clock = java.time.Clock.fixed(Instant.parse("2026-05-10T12:00:00Z"), java.time.ZoneOffset.UTC)
    private val expectedSequence = ICalSequence(clock).next()

    private val emailProps = EmailProperties(
        enabled = true,
        scheduling = EmailProperties.SenderConfig(from = "noreply@backlog.fyi", fromName = "Backlog.fyi"),
    )

    private val service by lazy {
        PlanFinalizationService(
            planningSessionService, backlogTaskService, plannedTaskService,
            planInviteDispatcher, emailProps, inviteDeliveryResolver, planWatermarkService,
            slotReminderService, ICalSequence(clock),
        )
    }

    private val userId = UUID.randomUUID()
    private val sessionId = UUID.randomUUID()
    private val sessionWeek = java.time.LocalDate.parse("2026-05-11")
    private val taskId1 = UUID.randomUUID()
    private val taskId2 = UUID.randomUUID()

    private val slot = AgreedTimeSlot("2026-05-11T09:00:00+02:00", "2026-05-11T11:00:00+02:00")

    private val planWithTasks = AgreedPlan(
        tasks = listOf(
            AgreedPlanTask(taskId = taskId1, title = "Task A", slots = listOf(slot)),
            AgreedPlanTask(taskId = taskId2, title = "Task B", slots = listOf(slot)),
        ),
        weekNote = "Agreed on A and B.",
    )

    @BeforeEach
    fun stubDefaults() {
        // No delivery by default so tests that don't care about email don't dispatch. Lenient because
        // diff-empty paths short-circuit before the email gate is consulted.
        Mockito.lenient().`when`(inviteDeliveryResolver.resolveEmailContext(any())).thenReturn(null)
        // complete() loads the session to resolve the finalizing week for carry-over. Lenient because
        // revisePlan/addTaskToSession paths don't consult it.
        Mockito.lenient().`when`(planningSessionService.findById(eq(userId), eq(sessionId)))
            .thenReturn(planningSession(sessionWeek))
    }

    private fun optInWithVerifiedEmail() {
        whenever(inviteDeliveryResolver.resolveEmailContext(userId))
            .thenReturn(InviteDeliveryResolver.EmailContext("alice@example.com", Locale.ENGLISH))
    }

    // ── Session completion ───────────────────────────────────────────────────

    @Test
    fun `complete delegates session finalization with the week note`() {
        service.complete(userId, sessionId, planWithTasks)

        verify(planningSessionService).completeSession(userId, sessionId, "Agreed on A and B.")
    }

    @Test
    fun `complete bumps carry-over reschedule counts for the finalizing week`() {
        service.complete(userId, sessionId, planWithTasks)

        verify(planningSessionService).bumpRescheduleCountsForCarriedOverTasks(userId, sessionWeek)
    }

    @Test
    fun `revisePlan does not bump carry-over reschedule counts`() {
        service.revisePlan(userId, sessionId, planWithTasks)

        verify(planningSessionService, never()).bumpRescheduleCountsForCarriedOverTasks(any(), any())
    }

    // ── Declined proposals (#232) ────────────────────────────────────────────

    @Test
    fun `complete records declined proposals, dropping malformed ids and tasks that were planned`() {
        val declined = UUID.randomUUID()
        val plan = planWithTasks.copy(declinedTaskIds = listOf(declined.toString(), "not-a-uuid", taskId1.toString()))

        service.complete(userId, sessionId, plan)

        verify(backlogTaskService).recordDeclinedProposals(userId, setOf(declined))
    }

    @Test
    fun `complete records nothing when no proposals were declined`() {
        service.complete(userId, sessionId, planWithTasks)

        verify(backlogTaskService, never()).recordDeclinedProposals(any(), any())
    }

    @Test
    fun `complete keeps the plan when recording declined proposals fails`() {
        val declined = UUID.randomUUID()
        whenever(backlogTaskService.recordDeclinedProposals(any(), any())).thenThrow(IllegalStateException("boom"))

        service.complete(userId, sessionId, planWithTasks.copy(declinedTaskIds = listOf(declined.toString())))

        verify(plannedTaskService).persist(eq(sessionId), eq(userId), eq(planWithTasks.tasks))
    }

    @Test
    fun `revisePlan ignores declined proposals so one week's no is counted once`() {
        service.revisePlan(userId, sessionId, planWithTasks.copy(declinedTaskIds = listOf(UUID.randomUUID().toString())))

        verify(backlogTaskService, never()).recordDeclinedProposals(any(), any())
    }

    // ── Task stamping ────────────────────────────────────────────────────────

    @Test
    fun `complete stamps session id onto all tasks with a backlog uuid`() {
        service.complete(userId, sessionId, planWithTasks)

        verify(backlogTaskService).stampPlanningSession(
            eq(userId),
            eq(listOf(taskId1, taskId2)),
            eq(sessionId),
        )
    }

    // ── Calendar invite dispatch ─────────────────────────────────────────────

    @Test
    fun `complete dispatches invites when delivery is eligible`() {
        optInWithVerifiedEmail()

        service.complete(userId, sessionId, planWithTasks)

        // No previous plan, so every task is a fresh invite (summary is irrelevant to dispatch).
        val captor = argumentCaptor<AgreedPlan>()
        verify(planInviteDispatcher).dispatch(
            eq("alice@example.com"),
            eq("noreply@backlog.fyi"),
            eq("Backlog.fyi"),
            captor.capture(),
            any(),
            eq(expectedSequence),
        )
        assertEquals(planWithTasks.tasks, captor.firstValue.tasks)
    }

    @Test
    fun `complete does not dispatch when delivery is not eligible`() {
        // stubDefaults() already returns null from the resolver.
        service.complete(userId, sessionId, planWithTasks)

        verify(planInviteDispatcher, never()).dispatch(any(), any(), any(), any(), any(), any())
    }

    // ── revisePlan ───────────────────────────────────────────────────────────

    @Test
    fun `revisePlan appends the revision note and never rewrites the week note`() {
        service.revisePlan(userId, sessionId, planWithTasks.copy(weekNote = "A rewritten week note", revisionNote = "Moved A."))

        verify(planningSessionService).appendRevisionNote(userId, sessionId, "Moved A.")
        verify(planningSessionService, never()).completeSession(any(), any(), anyOrNull())
    }

    @Test
    fun `revisePlan persists tasks diff-aware`() {
        service.revisePlan(userId, sessionId, planWithTasks)

        verify(plannedTaskService).persist(sessionId, userId, planWithTasks.tasks)
    }

    @Test
    fun `revisePlan stamps session id onto tasks with backlog ids`() {
        service.revisePlan(userId, sessionId, planWithTasks)

        verify(backlogTaskService).stampPlanningSession(
            eq(userId),
            eq(listOf(taskId1, taskId2)),
            eq(sessionId),
        )
    }

    @Test
    fun `revisePlan dispatches invites when opted in`() {
        optInWithVerifiedEmail()

        service.revisePlan(userId, sessionId, planWithTasks)

        val captor = argumentCaptor<AgreedPlan>()
        verify(planInviteDispatcher).dispatch(
            eq("alice@example.com"),
            eq("noreply@backlog.fyi"),
            eq("Backlog.fyi"),
            captor.capture(),
            any(),
            any(),
        )
        assertEquals(planWithTasks.tasks, captor.firstValue.tasks)
    }

    @Test
    fun `revisePlan does not dispatch when not opted in`() {
        service.revisePlan(userId, sessionId, planWithTasks)

        verify(planInviteDispatcher, never()).dispatch(any(), any(), any(), any(), any(), any())
    }

    // ── revisePlan: diff-based invite dispatch ─────────────────────────────────

    @Test
    fun `revisePlan sends no emails when the plan is unchanged`() {
        whenever(plannedTaskService.findForSession(userId, sessionId)).thenReturn(planWithTasks.tasks)

        service.revisePlan(userId, sessionId, planWithTasks)

        verify(planInviteDispatcher, never()).dispatch(any(), any(), any(), any(), any(), any())
        verify(planInviteDispatcher, never()).dispatchUpdates(any(), any(), any(), any(), any(), any())
        verify(planInviteDispatcher, never()).dispatchCancellations(any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `revisePlan invites only the newly added slot`() {
        whenever(plannedTaskService.findForSession(userId, sessionId))
            .thenReturn(listOf(AgreedPlanTask(taskId = taskId1, title = "Task A", slots = listOf(slot))))
        optInWithVerifiedEmail()

        service.revisePlan(userId, sessionId, planWithTasks)

        val captor = argumentCaptor<AgreedPlan>()
        verify(planInviteDispatcher).dispatch(any(), any(), any(), captor.capture(), any(), any())
        assertEquals(listOf(taskId2), captor.firstValue.tasks.map { it.taskId })
        verify(planInviteDispatcher, never()).dispatchUpdates(any(), any(), any(), any(), any(), any())
        verify(planInviteDispatcher, never()).dispatchCancellations(any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `revisePlan cancels invites for a removed task`() {
        whenever(plannedTaskService.findForSession(userId, sessionId)).thenReturn(planWithTasks.tasks)
        optInWithVerifiedEmail()

        // Drop Task B.
        val trimmed = AgreedPlan(tasks = listOf(planWithTasks.tasks[0]), weekNote = "Just A.")
        service.revisePlan(userId, sessionId, trimmed)

        val captor = argumentCaptor<List<AgreedPlanTask>>()
        verify(planInviteDispatcher).dispatchCancellations(any(), any(), any(), captor.capture(), any(), any())
        assertEquals(listOf(taskId2), captor.firstValue.map { it.taskId })
        verify(planInviteDispatcher, never()).dispatch(any(), any(), any(), any(), any(), any())
        verify(planInviteDispatcher, never()).dispatchUpdates(any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `revisePlan sends an update when a slot's title changes at the same time`() {
        whenever(plannedTaskService.findForSession(userId, sessionId))
            .thenReturn(listOf(AgreedPlanTask(taskId = taskId1, title = "Task A", slots = listOf(slot))))
        optInWithVerifiedEmail()

        val renamed = AgreedPlan(
            tasks = listOf(AgreedPlanTask(taskId = taskId1, title = "Task A (renamed)", slots = listOf(slot))),
            weekNote = "Renamed A.",
        )
        service.revisePlan(userId, sessionId, renamed)

        val captor = argumentCaptor<AgreedPlan>()
        verify(planInviteDispatcher).dispatchUpdates(any(), any(), any(), captor.capture(), any(), any())
        assertEquals(listOf(taskId1), captor.firstValue.tasks.map { it.taskId })
        verify(planInviteDispatcher, never()).dispatch(any(), any(), any(), any(), any(), any())
        verify(planInviteDispatcher, never()).dispatchCancellations(any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `revisePlan treats a time move as a cancellation plus a fresh invite`() {
        whenever(plannedTaskService.findForSession(userId, sessionId))
            .thenReturn(listOf(AgreedPlanTask(taskId = taskId1, title = "Task A", slots = listOf(slot))))
        optInWithVerifiedEmail()

        val movedSlot = AgreedTimeSlot("2026-05-13T14:00:00+02:00", "2026-05-13T16:00:00+02:00")
        val moved = AgreedPlan(
            tasks = listOf(AgreedPlanTask(taskId = taskId1, title = "Task A", slots = listOf(movedSlot))),
            weekNote = "Moved A.",
        )
        service.revisePlan(userId, sessionId, moved)

        verify(planInviteDispatcher).dispatch(any(), any(), any(), any(), any(), any())
        verify(planInviteDispatcher).dispatchCancellations(any(), any(), any(), any(), any(), any())
        verify(planInviteDispatcher, never()).dispatchUpdates(any(), any(), any(), any(), any(), any())
    }

    // ── addTaskToSession ─────────────────────────────────────────────────────

    @Test
    fun `addTaskToSession upserts single task`() {
        val task = AgreedPlanTask(taskId = taskId1, title = "Task A", slots = listOf(slot))
        service.addTaskToSession(userId, sessionId, task)

        verify(plannedTaskService).upsertSingleTask(sessionId, userId, task)
    }

    @Test
    fun `addTaskToSession stamps session when task has a backlog id`() {
        val task = AgreedPlanTask(taskId = taskId1, title = "Task A", slots = listOf(slot))
        service.addTaskToSession(userId, sessionId, task)

        verify(backlogTaskService).stampPlanningSession(eq(userId), eq(listOf(taskId1)), eq(sessionId))
    }

    @Test
    fun `addTaskToSession dispatches invite when opted in`() {
        optInWithVerifiedEmail()

        val task = AgreedPlanTask(taskId = taskId1, title = "Task A", slots = listOf(slot))
        service.addTaskToSession(userId, sessionId, task)

        verify(planInviteDispatcher).dispatch(any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `addTaskToSession does not dispatch when not opted in`() {
        val task = AgreedPlanTask(taskId = taskId1, title = "Task A", slots = listOf(slot))
        service.addTaskToSession(userId, sessionId, task)

        verify(planInviteDispatcher, never()).dispatch(any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `addTaskToSession reports whether an invite went out`() {
        val task = AgreedPlanTask(taskId = taskId1, title = "Task A", slots = listOf(slot))
        // A caller with nowhere to show the plan (the Telegram hand-off) tells the user instead.
        assertFalse(service.addTaskToSession(userId, sessionId, task))

        optInWithVerifiedEmail()
        assertTrue(service.addTaskToSession(userId, sessionId, task))
    }

    // ── changeTaskSlot ───────────────────────────────────────────────────────

    @Test
    fun `changeTaskSlot returns false when the task is not in the plan`() {
        whenever(plannedTaskService.findTaskInSession(userId, sessionId, taskId1)).thenReturn(null)

        val changed = service.changeTaskSlot(userId, sessionId, taskId1, slot)

        assertEquals(false, changed)
        verify(plannedTaskService, never()).upsertSingleTask(any(), any(), any())
    }

    @Test
    fun `changeTaskSlot upserts the task with only the new slot`() {
        val existing = AgreedPlanTask(taskId = taskId1, title = "Task A", notes = "n", slots = listOf(slot))
        whenever(plannedTaskService.findTaskInSession(userId, sessionId, taskId1)).thenReturn(existing)

        val newSlot = AgreedTimeSlot("2026-05-13T14:00:00+02:00", "2026-05-13T15:00:00+02:00")
        val changed = service.changeTaskSlot(userId, sessionId, taskId1, newSlot)

        assertEquals(true, changed)
        // Title/notes preserved, slots replaced by the single new slot.
        verify(plannedTaskService).upsertSingleTask(sessionId, userId, existing.copy(slots = listOf(newSlot)))
        verify(planWatermarkService).bump(userId)
    }

    @Test
    fun `changeTaskSlot syncs slot reminders against the previous slot`() {
        val existing = AgreedPlanTask(taskId = taskId1, title = "Task A", slots = listOf(slot))
        whenever(plannedTaskService.findTaskInSession(userId, sessionId, taskId1)).thenReturn(existing)

        val newSlot = AgreedTimeSlot("2026-05-13T14:00:00+02:00", "2026-05-13T15:00:00+02:00")
        service.changeTaskSlot(userId, sessionId, taskId1, newSlot)

        verify(slotReminderService).sync(
            eq(userId),
            eq(sessionId),
            eq(listOf(existing)),
            eq(listOf(existing.copy(slots = listOf(newSlot)))),
        )
    }

    @Test
    fun `changeTaskSlot to a new time cancels the old invite and issues a fresh one`() {
        val existing = AgreedPlanTask(taskId = taskId1, title = "Task A", slots = listOf(slot))
        whenever(plannedTaskService.findTaskInSession(userId, sessionId, taskId1)).thenReturn(existing)
        optInWithVerifiedEmail()

        val movedSlot = AgreedTimeSlot("2026-05-13T14:00:00+02:00", "2026-05-13T16:00:00+02:00")
        service.changeTaskSlot(userId, sessionId, taskId1, movedSlot)

        verify(planInviteDispatcher).dispatch(any(), any(), any(), any(), any(), any())
        verify(planInviteDispatcher).dispatchCancellations(any(), any(), any(), any(), any(), any())
        verify(planInviteDispatcher, never()).dispatchUpdates(any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `changeTaskSlot with the same start sends an update`() {
        val existing = AgreedPlanTask(taskId = taskId1, title = "Task A", slots = listOf(slot))
        whenever(plannedTaskService.findTaskInSession(userId, sessionId, taskId1)).thenReturn(existing)
        optInWithVerifiedEmail()

        // Same start, later end → a same-slot "changed" edit, not a move.
        val extended = AgreedTimeSlot(slot.startIso, "2026-05-11T12:00:00+02:00")
        service.changeTaskSlot(userId, sessionId, taskId1, extended)

        verify(planInviteDispatcher).dispatchUpdates(any(), any(), any(), any(), any(), any())
        verify(planInviteDispatcher, never()).dispatch(any(), any(), any(), any(), any(), any())
        verify(planInviteDispatcher, never()).dispatchCancellations(any(), any(), any(), any(), any(), any())
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun planningSession(weekStart: java.time.LocalDate) = PlanningSession(
        id = sessionId,
        userId = userId,
        conversationId = null,
        status = PlanningSessionStatus.ACTIVE,
        startedAt = Instant.parse("2026-05-08T10:00:00Z"),
        weekStart = weekStart,
        endedAt = null,
        weekNote = null,
    )
}
