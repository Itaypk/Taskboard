package dev.itayp.tasker.planning

import dev.itayp.nescioquid.openrouter.tool.ToolRegistry
import dev.itayp.tasker.ai.AiConversationManager
import dev.itayp.tasker.ai.TurnOutcome
import dev.itayp.tasker.ai.testModelSelection
import dev.itayp.tasker.calendar.CalendarDelivery
import dev.itayp.tasker.channel.BufferedConversationChannel
import dev.itayp.tasker.channel.ChannelInbound
import dev.itayp.tasker.channel.ChannelMessage
import dev.itayp.tasker.channel.ChannelType
import dev.itayp.tasker.channel.ChoiceOption
import dev.itayp.tasker.model.UserSettings
import dev.itayp.tasker.planning.WeeklyPlanningOrchestrator.Phase
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.UserSettingsService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.context.support.StaticMessageSource
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The stuck-task helper sits between the capacity question and the reconcile sweep (#232): its task
 * leaves the sweep, and its outcome reaches the planner either as a carry-over or as the helper section.
 */
class WeeklyPlanningTaskHelperFlowTest {

    private val userId = UUID.randomUUID()
    private val sessionId = UUID.randomUUID()
    private val weekStart = LocalDate.parse("2026-12-14")
    private val clock = Clock.fixed(Instant.parse("2026-12-13T09:00:00Z"), ZoneOffset.UTC)

    private val planningSessionService: PlanningSessionService = mock()
    private val promptAssembler: WeeklyPlanningPromptAssembler = mock()
    private val aiConversationManager: AiConversationManager = mock()
    private val reconciliationService: PlanningReconciliationService = mock()
    private val userSettingsService: UserSettingsService = mock()
    private val plannerTaskSelector: PlannerTaskSelector = mock()
    private val stuckTaskHelper: StuckTaskHelper = mock()
    private val messageSource = StaticMessageSource().apply { setUseCodeAsDefaultMessage(true) }

    private val orchestrator = WeeklyPlanningOrchestrator(
        planningSessionService = planningSessionService,
        planFinalizationService = mock(),
        promptAssembler = promptAssembler,
        aiConversationManager = aiConversationManager,
        planSubmissionInbox = mock(),
        planningToolContext = mock(),
        plannedTaskService = mock(),
        reconciliationService = reconciliationService,
        backlogTaskService = mock<BacklogTaskService>(),
        toolRegistry = mock<ToolRegistry>(),
        objectMapper = ObjectMapper(),
        messageSource = messageSource,
        userSettingsService = userSettingsService,
        plannerTaskSelector = plannerTaskSelector,
        recapRenderer = mock(),
        stuckTaskHelper = stuckTaskHelper,
        clock = clock,
        modelSelection = testModelSelection("test-model"),
    )

    private val stuck = StuckTask(
        taskId = UUID.randomUUID(),
        title = "Clean the garage",
        description = null,
        signal = StuckSignal.SLIPPED,
        count = 3,
        inReconcile = true,
    )
    private val other = UnfinishedPlannedTask(UUID.randomUUID(), "File taxes")
    private val offer = HelperState(
        stuck,
        HelperStep.OFFER,
        ChannelMessage.Choice("Clean the garage keeps slipping", listOf(ChoiceOption("look", "Let's look"))),
    )

    @BeforeEach
    fun stub() {
        whenever(userSettingsService.getOrCreate(userId)).thenReturn(
            UserSettings(
                userId = userId, displayName = null, contextBlock = null, timeZone = "UTC",
                preferredLanguage = "en", calendarDelivery = CalendarDelivery.NONE, gender = null,
                agentDescription = null, planningCron = null, weekStartDay = "MONDAY", autoArchiveDays = null,
            ),
        )
        whenever(userSettingsService.getLocale(userId)).thenReturn(Locale.ENGLISH)
        whenever(plannerTaskSelector.countCandidates(any(), any())).thenReturn(5)
        whenever(planningSessionService.startSession(any(), any(), anyOrNull())).thenReturn(
            PlanningSession(
                id = sessionId, userId = userId, conversationId = null, status = PlanningSessionStatus.ACTIVE,
                startedAt = clock.instant(), weekStart = weekStart, endedAt = null, weekNote = null,
            ),
        )
        whenever(reconciliationService.findUnfinishedTasks(userId, weekStart))
            .thenReturn(listOf(UnfinishedPlannedTask(stuck.taskId, stuck.title), other))
        whenever(stuckTaskHelper.offer(eq(userId), any(), eq("normal"), any(), any())).thenReturn(offer)
        whenever(promptAssembler.assembleSystemPrompt(any(), any(), any(), any(), any(), anyOrNull())).thenReturn("system")
        whenever(promptAssembler.renderKickoff(any(), any(), anyOrNull())).thenReturn("kickoff")
        whenever(aiConversationManager.startConversation(any(), any())).thenReturn(UUID.randomUUID())
        whenever(aiConversationManager.sendMessage(any(), any())).thenReturn(TurnOutcome.TextReply("hi"))
    }

    @Test
    fun `the helper asks first, and its task leaves the reconcile sweep`() {
        val channel = BufferedConversationChannel(ChannelType.DEV)
        orchestrator.start(userId, channel, weekStart)
        channel.drain()

        val phase = orchestrator.handleInbound(sessionId, ChannelInbound.Selection("normal"), channel)

        assertEquals(Phase.AWAITING_HELPER_REPLY, phase)
        assertEquals(offer.message, channel.drain().single())
        assertEquals(offer.message, orchestrator.pendingHelperChoice(sessionId))

        whenever(stuckTaskHelper.answer(eq(userId), eq(offer), any(), any()))
            .thenReturn(HelperReply.Finished(HelperOutcome.JustBusy(stuck)))
        val afterHelper = orchestrator.handleInbound(sessionId, ChannelInbound.Selection("busy"), channel)

        // Only the other task is reconciled: the helper already asked about the stuck one.
        assertEquals(Phase.AWAITING_RECONCILE_REPLY, afterHelper)
        val reconcile = channel.drain().single() as ChannelMessage.Choice
        assertEquals("planning.reconcile.question", reconcile.prompt)
        assertNull(orchestrator.pendingHelperChoice(sessionId))

        orchestrator.handleInbound(sessionId, ChannelInbound.Selection(WeeklyPlanningOrchestrator.RECONCILE_CARRY), channel)

        // "Just been busy" is a plain carry-over, next to the one reconcile carried.
        verify(promptAssembler).assembleSystemPrompt(
            eq(userId), any(), eq(weekStart), any(),
            eq(listOf(stuck.asCarryOver(), other)), eq(null),
        )
    }

    @Test
    fun `a breakdown or motivation answer goes to the planner as the helper section`() {
        whenever(reconciliationService.findUnfinishedTasks(userId, weekStart))
            .thenReturn(listOf(UnfinishedPlannedTask(stuck.taskId, stuck.title)))
        val channel = BufferedConversationChannel(ChannelType.DEV)
        orchestrator.start(userId, channel, weekStart)
        orchestrator.handleInbound(sessionId, ChannelInbound.Selection("normal"), channel)

        val outcome = HelperOutcome.Dreading(stuck)
        whenever(stuckTaskHelper.answer(eq(userId), eq(offer), any(), any())).thenReturn(HelperReply.Finished(outcome))
        val phase = orchestrator.handleInbound(sessionId, ChannelInbound.Selection("dreading"), channel)

        assertEquals(Phase.CONVERSING, phase)
        verify(promptAssembler).assembleSystemPrompt(eq(userId), any(), eq(weekStart), any(), eq(emptyList()), eq(outcome))
        verify(promptAssembler).renderKickoff(any(), eq(emptyList()), eq(outcome))
    }

    @Test
    fun `no helper means the usual reconcile sweep`() {
        whenever(stuckTaskHelper.offer(eq(userId), any(), any(), any(), any())).thenReturn(null)
        val channel = BufferedConversationChannel(ChannelType.DEV)
        orchestrator.start(userId, channel, weekStart)

        val phase = orchestrator.handleInbound(sessionId, ChannelInbound.Selection("light"), channel)

        assertEquals(Phase.AWAITING_RECONCILE_REPLY, phase)
    }
}
