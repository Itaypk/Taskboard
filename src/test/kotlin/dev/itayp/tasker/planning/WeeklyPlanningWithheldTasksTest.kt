package dev.itayp.tasker.planning

import dev.itayp.tasker.ai.AiConversationManager
import dev.itayp.tasker.ai.RequestedToolCall
import dev.itayp.tasker.ai.TurnOutcome
import dev.itayp.nescioquid.openrouter.tool.ToolRegistry
import dev.itayp.tasker.ai.testModelSelection
import dev.itayp.tasker.channel.BufferedConversationChannel
import dev.itayp.tasker.planning.dto.AgreedPlanTask
import dev.itayp.tasker.planning.dto.AgreedTimeSlot
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.UserSettingsService
import dev.itayp.tasker.channel.ChannelType
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.check
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.context.support.StaticMessageSource
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.test.assertEquals

/**
 * Revising a plan that holds tasks from a board AI may not read: the model gets their times and
 * nothing else, and they survive its submission, which otherwise replaces the whole plan.
 */
class WeeklyPlanningWithheldTasksTest {

    private val planningSessionService: PlanningSessionService = mock()
    private val planFinalizationService: PlanFinalizationService = mock()
    private val aiConversationManager: AiConversationManager = mock()
    private val promptAssembler: WeeklyPlanningPromptAssembler = mock()
    private val plannedTaskService: PlannedTaskService = mock()
    private val backlogTaskService: BacklogTaskService = mock()
    private val toolRegistry: ToolRegistry = mock()
    private val inbox = PlanSubmissionInbox()

    private val orchestrator = WeeklyPlanningOrchestrator(
        planningSessionService = planningSessionService,
        planFinalizationService = planFinalizationService,
        promptAssembler = promptAssembler,
        aiConversationManager = aiConversationManager,
        planSubmissionInbox = inbox,
        planningToolContext = mock(),
        plannedTaskService = plannedTaskService,
        reconciliationService = mock(),
        backlogTaskService = backlogTaskService,
        toolRegistry = toolRegistry,
        objectMapper = ObjectMapper(),
        messageSource = StaticMessageSource(),
        userSettingsService = mock<UserSettingsService>(),
        plannerTaskSelector = mock<PlannerTaskSelector>(),
        recapRenderer = mock(),
        stuckTaskHelper = mock(),
        clock = Clock.systemUTC(),
        modelSelection = testModelSelection("test-model"),
    )

    private val userId = UUID.randomUUID()
    private val sessionId = UUID.randomUUID()
    private val conversationId = UUID.randomUUID()
    private val shown = plannedTask("Shown", "2026-06-09T10:00:00Z", "2026-06-09T11:00:00Z")
    private val withheld = plannedTask("Private", "2026-06-10T10:00:00Z", "2026-06-10T11:00:00Z")

    @BeforeEach
    fun stub() {
        whenever(planningSessionService.findById(userId, sessionId)).thenReturn(
            PlanningSession(
                id = sessionId,
                userId = userId,
                conversationId = null,
                status = PlanningSessionStatus.COMPLETED,
                startedAt = Instant.parse("2026-06-08T08:00:00Z"),
                weekStart = LocalDate.parse("2026-06-08"),
                endedAt = Instant.parse("2026-06-08T08:30:00Z"),
                weekNote = "a plan",
            ),
        )
        whenever(plannedTaskService.findForSession(userId, sessionId)).thenReturn(listOf(shown, withheld))
        whenever(backlogTaskService.findIdsClosedToAi(userId, listOf(shown.taskId, withheld.taskId)))
            .thenReturn(setOf(withheld.taskId))
        whenever(promptAssembler.assembleRevisionSystemPrompt(any(), any(), any(), any(), any())).thenReturn("system")
        whenever(promptAssembler.renderReviseKickoff()).thenReturn("kickoff")
        whenever(aiConversationManager.startConversation(any(), any())).thenReturn(conversationId)
        whenever(toolRegistry.get("submit_plan")).thenReturn(SubmitPlanTool(inbox, JsonMapper.builder().findAndAddModules().build()))
        // The model drops the one task it can see.
        whenever(aiConversationManager.sendMessage(any(), any())).thenReturn(
            TurnOutcome.ToolCalls(listOf(RequestedToolCall("call-1", "submit_plan", """{"tasks":[],"message":"Done"}"""))),
        )
    }

    @Test
    fun `the prompt gets the withheld task's times only`() {
        orchestrator.startRevision(userId, sessionId, BufferedConversationChannel(ChannelType.DEV))

        verify(promptAssembler).assembleRevisionSystemPrompt(
            eq(userId), any(), eq(listOf(shown)), eq(withheld.slots), any(),
        )
    }

    @Test
    fun `a submission keeps the withheld task and drops the one the model left out`() {
        orchestrator.startRevision(userId, sessionId, BufferedConversationChannel(ChannelType.DEV))

        verify(planFinalizationService).revisePlan(eq(userId), eq(sessionId), check {
            assertEquals(listOf(withheld), it.tasks)
        })
    }

    private fun plannedTask(title: String, start: String, end: String) =
        AgreedPlanTask(taskId = UUID.randomUUID(), title = title, slots = listOf(AgreedTimeSlot(start, end)))
}
