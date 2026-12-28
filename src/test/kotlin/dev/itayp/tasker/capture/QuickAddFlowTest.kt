package dev.itayp.tasker.capture

import dev.itayp.tasker.calendar.CalendarDelivery
import dev.itayp.tasker.ai.AudioTranscriber
import dev.itayp.tasker.ai.InputModalitySupport
import dev.itayp.tasker.ai.access.AiAccessService
import dev.itayp.tasker.channel.AttachmentKind
import dev.itayp.tasker.channel.BufferedConversationChannel
import dev.itayp.tasker.channel.ChannelInbound
import dev.itayp.tasker.channel.ChannelMessage
import dev.itayp.tasker.channel.InboundAttachment
import dev.itayp.tasker.channel.VoiceInput
import dev.itayp.tasker.channel.MarkdownMessageFormatter
import dev.itayp.tasker.limits.UsageLimit
import dev.itayp.tasker.limits.UsageLimitException
import dev.itayp.tasker.limits.UsageLimitService
import dev.itayp.tasker.model.BacklogTask
import dev.itayp.tasker.model.BacklogTaskCategory
import dev.itayp.tasker.model.BoardRole
import dev.itayp.tasker.model.BoardSummary
import dev.itayp.tasker.model.CategoryColor
import dev.itayp.tasker.model.UserSettings
import dev.itayp.tasker.oneoff.CreatedEvents
import dev.itayp.tasker.oneoff.OneOffEvent
import dev.itayp.tasker.oneoff.OneOffEventDraft
import dev.itayp.tasker.oneoff.OneOffEventService
import dev.itayp.tasker.planning.CaptureIntent
import dev.itayp.tasker.planning.CapturedItem
import dev.itayp.tasker.planning.ClarifyOption
import dev.itayp.tasker.planning.ClarificationExchange
import dev.itayp.tasker.planning.EventDraft
import dev.itayp.tasker.planning.PlanFinalizationService
import dev.itayp.tasker.planning.PlanningSession
import dev.itayp.tasker.planning.PlanningSessionStatus
import dev.itayp.tasker.planning.PlanningSessionService
import dev.itayp.tasker.planning.QuickAddBoardsProvider
import dev.itayp.tasker.planning.SuggestionOutcome
import dev.itayp.tasker.planning.TaskDraft
import dev.itayp.tasker.planning.TaskSuggestionAgent
import dev.itayp.tasker.planning.dto.AgreedPlanTask
import dev.itayp.tasker.planning.UnsupportedModalityException
import dev.itayp.tasker.ratelimit.RateLimiter
import dev.itayp.tasker.service.BacklogTaskCategoryService
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.BoardMembershipService
import dev.itayp.tasker.service.BoardService
import dev.itayp.tasker.service.UserSettingsService
import dev.itayp.tasker.channel.ChannelType
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.check
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.context.support.ResourceBundleMessageSource
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QuickAddFlowTest {

    private val suggestionAgent: TaskSuggestionAgent = mock()
    private val backlogTaskService: BacklogTaskService = mock()
    private val oneOffEventService: OneOffEventService = mock()
    private val boardMembershipService: BoardMembershipService = mock()
    private val categoryService: BacklogTaskCategoryService = mock()
    private val userSettingsService: UserSettingsService = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val clock = Clock.fixed(Instant.parse("2026-06-11T10:00:00Z"), ZoneOffset.UTC)

    private val messageSource = ResourceBundleMessageSource().apply {
        setBasename("messages")
        setDefaultEncoding("UTF-8")
    }

    /** Allows everything by default; the rate-limit test swaps in a limiter that refuses. */
    private var rateLimiter = RateLimiter { true }

    private val planningSessionService: PlanningSessionService = mock()
    private val planFinalizationService: PlanFinalizationService = mock()

    private val transcriber: AudioTranscriber = mock()
    private val modalitySupport: InputModalitySupport = mock {
        on { supports(AttachmentKind.AUDIO) } doReturn true
    }
    private val voiceInput = VoiceInput(transcriber, modalitySupport, userSettingsService, messageSource, meterRegistry)

    private val usageLimitService: UsageLimitService = mock()
    private val boardService: BoardService = mock()
    private val aiAccessService: AiAccessService = mock()
    private val flow = QuickAddFlow(
        suggestionAgent, backlogTaskService, oneOffEventService, boardMembershipService, categoryService,
        userSettingsService, planningSessionService, planFinalizationService, messageSource, meterRegistry,
        { key -> rateLimiter.tryConsume(key) }, clock, voiceInput, usageLimitService,
        QuickAddBoardsProvider(boardService, aiAccessService),
    )

    /** Most tests only care about the state a round produced; the routing cases unwrap it themselves. */
    private fun advance(state: QuickAddState, inbound: ChannelInbound, channel: BufferedConversationChannel = channel()) =
        flow.handleInbound(userId, channel, state, inbound).stateOrNull()

    private val userId = UUID.randomUUID()
    private val voiceNote = InboundAttachment(AttachmentKind.AUDIO, byteArrayOf(9), "audio/ogg", format = "ogg")
    private val boardId = UUID.randomUUID()
    private val categoryId = UUID.randomUUID()

    @BeforeEach
    fun stub() {
        whenever(userSettingsService.getLocale(userId)).thenReturn(Locale.ENGLISH)
        whenever(userSettingsService.getOrCreate(userId)).thenReturn(userSettings())
        whenever(categoryService.getAllForUser(userId)).thenReturn(
            listOf(BacklogTaskCategory(categoryId, boardId, "Groceries", CategoryColor.MINT)),
        )
        whenever(boardMembershipService.resolveDefaultBoard(userId)).thenReturn(boardId)
    }

    private fun userSettings() = UserSettings(
        userId = userId,
        displayName = null,
        contextBlock = null,
        timeZone = "UTC",
        preferredLanguage = "en",
        calendarDelivery = CalendarDelivery.NONE,
        gender = null,
        agentDescription = null,
        planningCron = null,
        weekStartDay = null,
        autoArchiveDays = null,
    )

    private fun channel() = BufferedConversationChannel(ChannelType.DEV)

    private fun taskDraft(title: String = "Buy milk") =
        TaskDraft(title = title, categoryId = categoryId.toString(), priority = "medium")

    private fun taskItem(title: String = "Buy milk", deadline: String? = null): CapturedItem.Task =
        CapturedItem.Task(taskDraft(title).copy(deadline = deadline))

    private fun eventItem(
        title: String = "Parent-teacher conference",
        start: String = "2026-07-15T19:30:00Z",
        end: String? = "2026-07-15T20:30:00Z",
        location: String? = "School auditorium",
    ): CapturedItem.Event = CapturedItem.Event(
        EventDraft(title = title, startIso = start, endIso = end, location = location)
    )

    @Test
    fun `bare add asks for a description`() {
        val channel = channel()
        val state = flow.begin(userId, channel, null)

        assertIs<QuickAddState.AwaitingDescription>(state)
        assertIs<ChannelMessage.Text>(channel.drain().single())
    }

    @Test
    fun `add with text drafts a task and shows a confirmation card`() {
        whenever(suggestionAgent.quickAddDraft(eq(userId), eq("buy milk"), any(), eq(false), eq(false), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(taskItem())))
        val channel = channel()

        val state = flow.begin(userId, channel, "buy milk")

        val confirmation = assertIs<QuickAddState.AwaitingConfirmation>(state)
        assertEquals(1, confirmation.items.size)
        val card = channel.drain().single()
        assertIs<ChannelMessage.Choice>(card)
        assertTrue(card.prompt.contains("Buy milk"))
        assertEquals(
            listOf(QuickAddFlow.OPTION_SAVE, QuickAddFlow.OPTION_ADJUST, QuickAddFlow.OPTION_CANCEL),
            card.options.map { it.id },
        )
    }

    @Test
    fun `add captures a mixed batch of one task and one event`() {
        whenever(suggestionAgent.quickAddDraft(eq(userId), any(), any(), eq(false), eq(false), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(eventItem(), taskItem("Prep questions"))))
        val channel = channel()

        val state = flow.begin(userId, channel, "parent-teacher conference Wed 7:30pm + prep questions")

        val confirmation = assertIs<QuickAddState.AwaitingConfirmation>(state)
        assertEquals(2, confirmation.items.size)
        val card = assertIs<ChannelMessage.Choice>(channel.drain().single())
        assertTrue(card.prompt.contains("Parent-teacher conference"))
        assertTrue(card.prompt.contains("Prep questions"))
    }

    @Test
    fun `save persists tasks and events and ends the flow`() {
        val createdTask: BacklogTask = mock()
        whenever(createdTask.id).thenReturn(UUID.randomUUID())
        whenever(createdTask.title).thenReturn("Prep questions")
        whenever(backlogTaskService.createTask(eq(userId), eq(boardId), any())).thenReturn(createdTask)
        val createdEvent = OneOffEvent(
            id = UUID.randomUUID(),
            userId = userId,
            boardId = boardId,
            title = "Parent-teacher conference",
            startsAt = Instant.parse("2026-07-15T19:30:00Z"),
            endsAt = Instant.parse("2026-07-15T20:30:00Z"),
            location = "School auditorium",
            notes = null,
            icalUid = "uid-1",
            cancelledAt = null,
        )
        whenever(oneOffEventService.createEvents(eq(userId), eq(boardId), any()))
            .thenReturn(CreatedEvents(listOf(createdEvent), invitesScheduled = true))

        val state = QuickAddState.AwaitingConfirmation(
            items = listOf(eventItem(), taskItem("Prep questions")),
            originalRequest = "ptc + prep",
            clarifications = emptyList(),
            createdAt = clock.instant(),
        )
        val channel = channel()

        val next = advance(state, ChannelInbound.Selection(QuickAddFlow.OPTION_SAVE), channel)

        assertNull(next)
        verify(backlogTaskService).createTask(eq(userId), eq(boardId), check {
            assertEquals("Prep questions", it.title)
        })
        verify(oneOffEventService).createEvents(eq(userId), eq(boardId), check<List<OneOffEventDraft>> {
            assertEquals(1, it.size)
            assertEquals("Parent-teacher conference", it[0].title)
        })
        assertEquals(1.0, meterRegistry.counter("tasker.quickadd.outcome", "result", "saved", "channel", "dev").count())
        val sent = channel.drain()
        // One "Added: ..." message; no invite-skipped warning when invitesScheduled is true.
        assertEquals(1, sent.size)
        val saved = assertIs<ChannelMessage.Text>(sent.single())
        assertTrue(saved.text.contains("Parent-teacher conference"))
        assertTrue(saved.text.contains("Prep questions"))
    }

    @Test
    fun `save over a usage limit saves nothing and says what's full`() {
        doThrow(UsageLimitException(UsageLimit.OPEN_TASKS_PER_BOARD, 5_000))
            .whenever(usageLimitService).requireRoomForTasks(userId, boardId, 2)
        val state = QuickAddState.AwaitingConfirmation(
            items = listOf(taskItem("One"), taskItem("Two")),
            originalRequest = "one and two",
            clarifications = emptyList(),
            createdAt = clock.instant(),
        )
        val channel = channel()

        advance(state, ChannelInbound.Selection(QuickAddFlow.OPTION_SAVE), channel)

        verify(backlogTaskService, never()).createTask(any(), any(), any())
        val sent = assertIs<ChannelMessage.Text>(channel.drain().single())
        assertTrue(sent.text.startsWith("Nothing was saved"))
    }

    @Test
    fun `save surfaces an invite-skipped warning when the user has no calendar-invite channel`() {
        val createdEvent = OneOffEvent(
            id = UUID.randomUUID(),
            userId = userId,
            boardId = boardId,
            title = "Flight",
            startsAt = Instant.parse("2026-08-01T05:00:00Z"),
            endsAt = Instant.parse("2026-08-01T09:00:00Z"),
            location = null,
            notes = null,
            icalUid = "uid-2",
            cancelledAt = null,
        )
        whenever(oneOffEventService.createEvents(eq(userId), eq(boardId), any()))
            .thenReturn(CreatedEvents(listOf(createdEvent), invitesScheduled = false))

        val state = QuickAddState.AwaitingConfirmation(
            items = listOf(eventItem(title = "Flight", location = null)),
            originalRequest = "flight",
            clarifications = emptyList(),
            createdAt = clock.instant(),
        )
        val channel = channel()

        advance(state, ChannelInbound.Selection(QuickAddFlow.OPTION_SAVE), channel)

        val sent = channel.drain().filterIsInstance<ChannelMessage.Text>()
        // First message is the "Added: ..." line; second is the invite-skipped warning.
        assertEquals(2, sent.size)
        assertTrue(sent[0].text.contains("Flight"))
        // The warning text comes from messages.properties — non-empty is enough here.
        assertTrue(sent[1].text.isNotBlank())
    }

    @Test
    fun `cancel ends the flow without saving`() {
        val state = QuickAddState.AwaitingConfirmation(
            items = listOf(taskItem()),
            originalRequest = "buy milk",
            clarifications = emptyList(),
            createdAt = clock.instant(),
        )
        val channel = channel()

        val next = advance(state, ChannelInbound.Selection(QuickAddFlow.OPTION_CANCEL), channel)

        assertNull(next)
        verify(backlogTaskService, never()).createTask(any(), any(), any())
        verify(oneOffEventService, never()).createEvents(any(), any(), any())
        assertEquals(1.0, meterRegistry.counter("tasker.quickadd.outcome", "result", "cancelled", "channel", "dev").count())
    }

    @Test
    fun `free text on the card is treated as an adjustment`() {
        whenever(suggestionAgent.quickAddRevise(eq(userId), eq("buy milk"), any(), eq("make it oat milk"), any(), eq(false), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(taskItem("Buy oat milk"))))
        val state = QuickAddState.AwaitingConfirmation(
            items = listOf(taskItem()),
            originalRequest = "buy milk",
            clarifications = emptyList(),
            createdAt = clock.instant(),
        )
        val channel = channel()

        val next = advance(state, ChannelInbound.Text("make it oat milk"), channel)

        val confirmation = assertIs<QuickAddState.AwaitingConfirmation>(next)
        val task = assertIs<CapturedItem.Task>(confirmation.items.single())
        assertEquals("Buy oat milk", task.draft.title)
    }

    @Test
    fun `vague input asks a clarifying question, then drafts from the answer`() {
        whenever(suggestionAgent.quickAddDraft(eq(userId), eq("fix it"), any(), eq(false), eq(false), anyOrNull()))
            .thenReturn(SuggestionOutcome.Clarify("Which area?", listOf(ClarifyOption("home", "Home"), ClarifyOption("work", "Work"))))
            .thenReturn(SuggestionOutcome.Draft(listOf(taskItem("Fix the kitchen sink"))))
        val channel = channel()

        val clarifying = flow.begin(userId, channel, "fix it")

        val state = assertIs<QuickAddState.AwaitingClarification>(clarifying)
        assertEquals(1, state.rounds)
        val q = assertIs<ChannelMessage.Choice>(channel.drain().single())
        assertEquals(listOf("o0", "o1", QuickAddFlow.OPTION_EXPLAIN), q.options.map { it.id })

        val answered = advance(state, ChannelInbound.Selection("o0"), channel())

        assertIs<QuickAddState.AwaitingConfirmation>(answered)
        val clarificationsCaptor = argumentCaptor<List<ClarificationExchange>>()
        verify(suggestionAgent, times(2)).quickAddDraft(eq(userId), eq("fix it"), clarificationsCaptor.capture(), eq(false), eq(false), anyOrNull())
        assertEquals(ClarificationExchange("Which area?", "Home"), clarificationsCaptor.lastValue.single())
    }

    @Test
    fun `clarification budget forces a draft on the last round`() {
        val state = QuickAddState.AwaitingClarification(
            op = PendingOp.Draft("fix it", emptyList()),
            question = "Which area?",
            options = listOf(ClarifyOption("o0", "Home")),
            rounds = QuickAddFlow.MAX_CLARIFY_ROUNDS,
            createdAt = clock.instant(),
        )
        whenever(suggestionAgent.quickAddDraft(eq(userId), eq("fix it"), any(), eq(true), eq(false), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(taskItem("Fix the sink"))))

        val next = advance(state, ChannelInbound.Text("the kitchen"), channel())

        assertIs<QuickAddState.AwaitingConfirmation>(next)
        verify(suggestionAgent).quickAddDraft(eq(userId), eq("fix it"), any(), eq(true), eq(false), anyOrNull())
    }

    @Test
    fun `a photo starts a capture, echoes what was read, and shows the card`() {
        val png = InboundAttachment(AttachmentKind.IMAGE, byteArrayOf(1, 2, 3), "image/jpeg")
        whenever(suggestionAgent.quickAddDraftFromMedia(eq(userId), eq(listOf(png)), anyOrNull(), eq(false), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(eventItem()), sourceText = "Party at 4pm on Saturday"))
        val channel = channel()

        val state = flow.beginFromMedia(userId, channel, listOf(png), caption = null)

        val confirmation = assertIs<QuickAddState.AwaitingConfirmation>(state)
        // The model's read-back replaces the typed request, so later rounds need no attachment.
        assertEquals("Party at 4pm on Saturday", confirmation.originalRequest)
        val messages = channel.drain()
        val echo = assertIs<ChannelMessage.Text>(messages.first())
        assertTrue(echo.text.contains("Party at 4pm on Saturday"))
        assertIs<ChannelMessage.Choice>(messages.last())
        assertEquals(1.0, meterRegistry.counter("tasker.quickadd.media", "kind", "image", "result", "captured").count())
    }

    @Test
    fun `a voice note whose modality the model cannot accept ends the flow with an explanation`() {
        val voice = InboundAttachment(AttachmentKind.AUDIO, byteArrayOf(1), "audio/ogg", format = "ogg")
        whenever(suggestionAgent.quickAddDraftFromMedia(any(), any(), anyOrNull(), any(), anyOrNull()))
            .thenThrow(UnsupportedModalityException(listOf(AttachmentKind.AUDIO)))
        val channel = channel()

        val next = flow.beginFromMedia(userId, channel, listOf(voice), caption = null)

        assertNull(next)
        val reply = assertIs<ChannelMessage.Text>(channel.drain().single())
        assertTrue(reply.text.contains("voice messages"))
        assertEquals(1.0, meterRegistry.counter("tasker.quickadd.media", "kind", "audio", "result", "unsupported").count())
    }

    @Test
    fun `a PDF the model cannot read is declined as a PDF, and a file's read-back is echoed as a file's`() {
        val pdf = InboundAttachment(AttachmentKind.DOCUMENT, byteArrayOf(1), "application/pdf", filename = "ticket.pdf")
        whenever(suggestionAgent.quickAddDraftFromMedia(eq(userId), eq(listOf(pdf)), anyOrNull(), any(), anyOrNull()))
            .thenThrow(UnsupportedModalityException(listOf(AttachmentKind.DOCUMENT)))
        val declined = channel()

        assertNull(flow.beginFromMedia(userId, declined, listOf(pdf), caption = null))
        assertTrue(assertIs<ChannelMessage.Text>(declined.drain().single()).text.contains("PDFs"))

        val invitation = InboundAttachment(AttachmentKind.TEXT, "BEGIN:VEVENT".toByteArray(), "text/calendar", filename = "invite.ics")
        whenever(suggestionAgent.quickAddDraftFromMedia(eq(userId), eq(listOf(invitation)), anyOrNull(), any(), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(taskItem()), sourceText = "Mia's party on Saturday"))
        val read = channel()

        flow.beginFromMedia(userId, read, listOf(invitation), caption = "buy a present")

        val echo = assertIs<ChannelMessage.Text>(read.drain().first())
        assertTrue(echo.text.startsWith("📄"))
        assertEquals(1.0, meterRegistry.counter("tasker.quickadd.media", "kind", "text", "result", "captured").count())
    }

    @Test
    fun `media falls back to its caption when the model reads nothing back`() {
        val png = InboundAttachment(AttachmentKind.IMAGE, byteArrayOf(1), "image/jpeg")
        whenever(suggestionAgent.quickAddDraftFromMedia(any(), any(), anyOrNull(), any(), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(taskItem())))
        val channel = channel()

        val state = flow.beginFromMedia(userId, channel, listOf(png), caption = "add this")

        assertEquals("add this", assertIs<QuickAddState.AwaitingConfirmation>(state).originalRequest)
        // No read-back, so nothing is echoed — just the card.
        assertIs<ChannelMessage.Choice>(channel.drain().single())
    }

    @Test
    fun `media sent mid-capture restarts the capture from the attachment`() {
        val png = InboundAttachment(AttachmentKind.IMAGE, byteArrayOf(1), "image/jpeg")
        val state = QuickAddState.AwaitingAdjustment(
            items = listOf(taskItem()),
            originalRequest = "buy milk",
            clarifications = emptyList(),
            createdAt = clock.instant(),
        )
        whenever(suggestionAgent.quickAddDraftFromMedia(any(), any(), anyOrNull(), any(), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(eventItem()), sourceText = "Party at 4pm"))

        val next = advance(state, ChannelInbound.Media(listOf(png)), channel())

        assertEquals("Party at 4pm", assertIs<QuickAddState.AwaitingConfirmation>(next).originalRequest)
        verify(suggestionAgent, never()).quickAddRevise(any(), any(), any(), any(), any(), any(), anyOrNull())
    }

    @Test
    fun `a voice note answering a clarifying question is that answer`() {
        val state = QuickAddState.AwaitingClarification(
            op = PendingOp.Draft("fix it", emptyList()),
            question = "Which area?",
            options = listOf(ClarifyOption("o0", "Home")),
            rounds = 1,
            createdAt = clock.instant(),
        )
        whenever(transcriber.transcribe(eq(voiceNote), any())).thenReturn("the kitchen sink")
        whenever(suggestionAgent.quickAddDraft(eq(userId), eq("fix it"), any(), any(), eq(false), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(taskItem("Fix the kitchen sink"))))
        val channel = channel()

        val next = advance(state, ChannelInbound.Media(listOf(voiceNote)), channel)

        assertIs<QuickAddState.AwaitingConfirmation>(next)
        verify(suggestionAgent).quickAddDraft(
            eq(userId), eq("fix it"), eq(listOf(ClarificationExchange("Which area?", "the kitchen sink"))),
            any(), eq(false), anyOrNull(),
        )
        verify(suggestionAgent, never()).quickAddDraftFromMedia(any(), any(), anyOrNull(), any(), anyOrNull())
        val heard = assertIs<ChannelMessage.Text>(channel.drain().first())
        assertTrue(heard.text.contains("the kitchen sink"))
    }

    @Test
    fun `a voice note at the adjust prompt revises the draft instead of starting over`() {
        val state = QuickAddState.AwaitingAdjustment(
            items = listOf(taskItem()),
            originalRequest = "buy milk",
            clarifications = emptyList(),
            createdAt = clock.instant(),
        )
        whenever(transcriber.transcribe(eq(voiceNote), any())).thenReturn("make it oat milk")
        whenever(suggestionAgent.quickAddRevise(any(), any(), any(), any(), any(), any(), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(taskItem("Buy oat milk"))))

        val next = advance(state, ChannelInbound.Media(listOf(voiceNote), caption = "also"), channel())

        assertEquals("buy milk", assertIs<QuickAddState.AwaitingConfirmation>(next).originalRequest)
        verify(suggestionAgent).quickAddRevise(
            eq(userId), eq("buy milk"), any(), eq("also\n\nmake it oat milk"), any(), eq(false), anyOrNull(),
        )
        verify(suggestionAgent, never()).quickAddDraftFromMedia(any(), any(), anyOrNull(), any(), anyOrNull())
    }

    @Test
    fun `a voice answer with no transcription model keeps the question open and asks to type`() {
        whenever(modalitySupport.supports(AttachmentKind.AUDIO)).thenReturn(false)
        val state = QuickAddState.AwaitingAdjustment(
            items = listOf(taskItem()),
            originalRequest = "buy milk",
            clarifications = emptyList(),
            createdAt = clock.instant(),
        )
        val channel = channel()

        val next = advance(state, ChannelInbound.Media(listOf(voiceNote)), channel)

        assertEquals(state, next)
        assertEquals("I can't listen to voice messages yet. Please type it instead.", assertIs<ChannelMessage.Text>(channel.drain().single()).text)
        verify(transcriber, never()).transcribe(any(), any())
        verify(suggestionAgent, never()).quickAddRevise(any(), any(), any(), any(), any(), any(), anyOrNull())
    }

    @Test
    fun `a voice note that is all silence keeps the question open`() {
        val state = QuickAddState.AwaitingAdjustment(
            items = listOf(taskItem()),
            originalRequest = "buy milk",
            clarifications = emptyList(),
            createdAt = clock.instant(),
        )
        whenever(transcriber.transcribe(any(), any())).thenReturn("")
        val channel = channel()

        val next = advance(state, ChannelInbound.Media(listOf(voiceNote)), channel)

        assertEquals(state, next)
        assertEquals("I couldn't make out that voice message. Try recording it again, or type it.", assertIs<ChannelMessage.Text>(channel.drain().single()).text)
        verify(suggestionAgent, never()).quickAddRevise(any(), any(), any(), any(), any(), any(), anyOrNull())
    }

    @Test
    fun `a voice note as the description still drafts from the transcript in one call`() {
        whenever(suggestionAgent.quickAddDraftFromMedia(eq(userId), eq(listOf(voiceNote)), anyOrNull(), eq(false), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(taskItem("Call the plumber")), sourceText = "call the plumber"))

        val next = advance(QuickAddState.AwaitingDescription(clock.instant()), ChannelInbound.Media(listOf(voiceNote)), channel())

        assertIs<QuickAddState.AwaitingConfirmation>(next)
        verify(transcriber, never()).transcribe(any(), any())
    }

    @Test
    fun `unparseable output ends the flow`() {
        whenever(suggestionAgent.quickAddDraft(any(), any(), any(), any(), any(), anyOrNull()))
            .thenReturn(SuggestionOutcome.Unparseable)
        val channel = channel()

        val next = flow.begin(userId, channel, "asdfgh")

        assertNull(next)
        assertIs<ChannelMessage.Text>(channel.drain().single())
    }

    @Test
    fun `event whose start is in the past is dropped during validation`() {
        // 2026-06-11 is "today" per the fixed clock; this event is well in the past.
        whenever(suggestionAgent.quickAddDraft(any(), any(), any(), any(), any(), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(eventItem(start = "2025-01-01T10:00:00Z", end = "2025-01-01T11:00:00Z"))))
        val channel = channel()

        val next = flow.begin(userId, channel, "old event")

        // The single dropped event leaves nothing to confirm — flow ends with unparseable.
        assertNull(next)
        assertIs<ChannelMessage.Text>(channel.drain().single())
    }

    @Test
    fun `event with no end time validates with a default 60-minute duration`() {
        whenever(suggestionAgent.quickAddDraft(any(), any(), any(), any(), any(), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(eventItem(start = "2026-07-15T19:30:00Z", end = null))))
        val channel = channel()

        val state = flow.begin(userId, channel, "ptc")

        val confirmation = assertIs<QuickAddState.AwaitingConfirmation>(state)
        val event = assertIs<CapturedItem.Event>(confirmation.items.single())
        // endIso is populated with start + 60min (formatted with offset).
        assertTrue(event.draft.endIso?.startsWith("2026-07-15T20:30") == true)
    }

    // --- Unprompted messages (docs/FREE-TEXT-CAPTURE.md) ---------------------------------------

    @Test
    fun `an unprompted message captures like add does`() {
        whenever(suggestionAgent.quickAddDraft(eq(userId), eq("buy milk"), any(), eq(false), eq(true), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(taskItem())))
        val channel = channel()

        val entry = flow.beginUnprompted(userId, channel, "buy milk")

        val state = assertIs<CaptureEntry.Captured>(entry).state
        assertIs<QuickAddState.AwaitingConfirmation>(state)
        assertIs<ChannelMessage.Choice>(channel.drain().single())
        assertEquals(1.0, meterRegistry.counter("tasker.quickadd.entry", "source", "unprompted").count())
    }

    @Test
    fun `an unprompted message the model calls not-a-capture is routed, not drafted`() {
        whenever(suggestionAgent.quickAddDraft(any(), any(), any(), any(), eq(true), anyOrNull()))
            .thenReturn(SuggestionOutcome.NotACapture(CaptureIntent.CURRENT))
        val channel = channel()

        val entry = flow.beginUnprompted(userId, channel, "what's on for today?")

        assertEquals(CaptureIntent.CURRENT, assertIs<CaptureEntry.Routed>(entry).intent)
        // The channel decides what to say for a routed message; the flow says nothing.
        assertTrue(channel.drain().isEmpty())
        assertEquals(1.0, meterRegistry.counter("tasker.quickadd.route", "intent", "current").count())
        assertEquals(1.0, meterRegistry.counter("tasker.quickadd.outcome", "result", "not_a_capture", "channel", "dev").count())
    }

    @Test
    fun `the not-a-capture shape is never offered to add or to a later round of a live capture`() {
        whenever(suggestionAgent.quickAddDraft(any(), any(), any(), any(), any(), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(taskItem())))
        whenever(suggestionAgent.quickAddRevise(any(), any(), any(), any(), any(), any(), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(taskItem())))

        val state = flow.begin(userId, channel(), "buy milk")
        verify(suggestionAgent).quickAddDraft(eq(userId), eq("buy milk"), any(), eq(false), eq(false), anyOrNull())

        // Adjusting the draft revises it — there is no route out of a capture the user is fixing.
        advance(state!!, ChannelInbound.Text("make it two"), channel())
        verify(suggestionAgent).quickAddRevise(eq(userId), any(), any(), eq("make it two"), any(), eq(false), anyOrNull())
    }

    @Test
    fun `an unprompted voice note may be routed, but an unprompted photo is always a capture`() {
        val voice = InboundAttachment(AttachmentKind.AUDIO, byteArrayOf(1), "audio/ogg", format = "ogg")
        whenever(suggestionAgent.quickAddDraftFromMedia(any(), eq(listOf(voice)), anyOrNull(), eq(true), anyOrNull()))
            .thenReturn(SuggestionOutcome.NotACapture(CaptureIntent.PLAN))

        val entry = flow.beginUnpromptedFromMedia(userId, channel(), listOf(voice), caption = null)

        assertEquals(CaptureIntent.PLAN, assertIs<CaptureEntry.Routed>(entry).intent)

        // The same unprompted entry point, but a photo: the shape is not offered at all, so there
        // is no way for the model to decline an image it should just be reading.
        val png = InboundAttachment(AttachmentKind.IMAGE, byteArrayOf(1), "image/jpeg")
        whenever(suggestionAgent.quickAddDraftFromMedia(any(), eq(listOf(png)), anyOrNull(), eq(false), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(taskItem())))

        val photoEntry = flow.beginUnpromptedFromMedia(userId, channel(), listOf(png), caption = null)

        assertIs<QuickAddState.AwaitingConfirmation>(assertIs<CaptureEntry.Captured>(photoEntry).state)
    }

    @Test
    fun `a rate-limited capture says so and makes no model call`() {
        rateLimiter = RateLimiter { false }
        val channel = channel()

        val entry = flow.beginUnprompted(userId, channel, "buy milk")

        assertNull(assertIs<CaptureEntry.Captured>(entry).state)
        assertIs<ChannelMessage.Text>(channel.drain().single())
        verify(suggestionAgent, never()).quickAddDraft(any(), any(), any(), any(), any(), anyOrNull())
        assertEquals(1.0, meterRegistry.counter("tasker.quickadd.outcome", "result", "rate_limited", "channel", "dev").count())
    }

    @Test
    fun `a bare add costs nothing against the rate limit`() {
        rateLimiter = RateLimiter { false }
        val channel = channel()

        // No description yet, so no model call to charge for — the limit applies to the draft that
        // follows, not to being asked what to add.
        assertIs<QuickAddState.AwaitingDescription>(flow.begin(userId, channel, null))
        assertIs<ChannelMessage.Text>(channel.drain().single())
    }

    // ── The plan hand-off (docs/FREE-TEXT-CAPTURE.md D6) ─────────────────────────────────────────

    private val planSessionId = UUID.randomUUID()

    /** Today is Thursday 2026-06-11; the planned week runs Mon 08 – Sun 14. */
    private fun stubCurrentPlan(weekStart: LocalDate = LocalDate.parse("2026-06-08")) {
        whenever(planningSessionService.findCurrentPlan(userId)).thenReturn(
            PlanningSession(
                id = planSessionId,
                userId = userId,
                conversationId = null,
                status = PlanningSessionStatus.COMPLETED,
                startedAt = Instant.parse("2026-06-08T08:00:00Z"),
                weekStart = weekStart,
                endedAt = Instant.parse("2026-06-08T08:30:00Z"),
                weekNote = "a plan",
            ),
        )
    }

    @Test
    fun `saving without confirmation validates the draft, falls back to a category, and saves to the default board`() {
        val taskId = stubCreatedTask(title = "Call the plumber")

        val saved = flow.saveWithoutConfirmation(userId, listOf(CapturedItem.Task(TaskDraft(title = "Call the plumber", priority = "URGENT!"))))

        assertEquals(listOf("Call the plumber"), saved?.titles)
        assertEquals(listOf(taskId), saved?.taskIds)
        assertEquals(boardId, saved?.boardId)
        assertEquals(1.0, meterRegistry.counter("tasker.quickadd.outcome", "result", "saved", "channel", "email").count())
        verify(backlogTaskService).createTask(eq(userId), eq(boardId), check {
            assertEquals(categoryId.toString(), it.categoryId)
            assertNull(it.priority)
        })
    }

    @Test
    fun `saving without confirmation saves nothing when no item survives validation`() {
        val pastEvent = CapturedItem.Event(EventDraft(title = "Yesterday", startIso = "2020-01-01T10:00:00Z"))

        assertNull(flow.saveWithoutConfirmation(userId, listOf(pastEvent)))
        verify(backlogTaskService, never()).createTask(any(), any(), any())
    }

    private fun stubCreatedTask(id: UUID = UUID.randomUUID(), title: String = "Buy milk"): UUID {
        val created: BacklogTask = mock()
        whenever(created.id).thenReturn(id)
        whenever(created.title).thenReturn(title)
        whenever(backlogTaskService.createTask(eq(userId), eq(boardId), any())).thenReturn(created)
        return id
    }

    private fun confirmation(items: List<CapturedItem>, planThisWeek: Boolean = false) =
        QuickAddState.AwaitingConfirmation(
            items = items,
            originalRequest = "buy milk",
            clarifications = emptyList(),
            createdAt = clock.instant(),
            planThisWeek = planThisWeek,
        )

    @Test
    fun `a waiting draft saves to the board it was made for after the default board changes`() {
        val draftedOn = UUID.randomUUID()
        whenever(boardMembershipService.isMember(userId, draftedOn)).thenReturn(true)
        val created: BacklogTask = mock()
        whenever(created.id).thenReturn(UUID.randomUUID())
        whenever(created.title).thenReturn("Buy milk")
        whenever(backlogTaskService.createTask(eq(userId), eq(draftedOn), any())).thenReturn(created)

        advance(confirmation(listOf(taskItem())).copy(boardId = draftedOn), ChannelInbound.Selection(QuickAddFlow.OPTION_SAVE))

        verify(backlogTaskService).createTask(eq(userId), eq(draftedOn), any())
    }

    @Test
    fun `saving a task the user asked for this week offers a day in the plan`() {
        stubCreatedTask()
        stubCurrentPlan()
        val channel = channel()

        val next = advance(
            confirmation(listOf(taskItem()), planThisWeek = true),
            ChannelInbound.Selection(QuickAddFlow.OPTION_SAVE),
            channel,
        )

        val offer = assertIs<QuickAddState.AwaitingPlanDay>(next)
        // Today onward, through the last day of the planned week.
        assertEquals(
            listOf("2026-06-11", "2026-06-12", "2026-06-13", "2026-06-14").map(LocalDate::parse),
            offer.days,
        )
        assertEquals(30L, offer.minutes)
        assertEquals(planSessionId, offer.sessionId)
        val picker = assertIs<ChannelMessage.Choice>(channel.drain().last())
        // One option per day, plus the way out.
        assertEquals(5, picker.options.size)
        assertEquals(QuickAddFlow.OPTION_PLAN_SKIP, picker.options.last().id)
        assertEquals(1.0, meterRegistry.counter("tasker.quickadd.plan", "result", "offered").count())
    }

    @Test
    fun `a deadline inside the planned week is enough on its own`() {
        stubCreatedTask()
        stubCurrentPlan()

        val next = advance(
            confirmation(listOf(taskItem(deadline = "2026-06-12"))),
            ChannelInbound.Selection(QuickAddFlow.OPTION_SAVE),
        )

        assertIs<QuickAddState.AwaitingPlanDay>(next)
    }

    @Test
    fun `nothing is offered for a task that says nothing about this week`() {
        stubCreatedTask()
        stubCurrentPlan()

        val next = advance(
            confirmation(listOf(taskItem(deadline = "2026-07-01"))),
            ChannelInbound.Selection(QuickAddFlow.OPTION_SAVE),
        )

        assertNull(next)
        verify(planFinalizationService, never()).addTaskToSession(any(), any(), any())
    }

    @Test
    fun `nothing is offered when the week has no finalized plan`() {
        stubCreatedTask()
        whenever(planningSessionService.findCurrentPlan(userId)).thenReturn(null)

        val next = advance(
            confirmation(listOf(taskItem()), planThisWeek = true),
            ChannelInbound.Selection(QuickAddFlow.OPTION_SAVE),
        )

        assertNull(next)
    }

    @Test
    fun `nothing is offered for a multi-item capture`() {
        stubCreatedTask()
        stubCurrentPlan()

        val next = advance(
            confirmation(listOf(taskItem("Buy milk"), taskItem("Buy bread")), planThisWeek = true),
            ChannelInbound.Selection(QuickAddFlow.OPTION_SAVE),
        )

        assertNull(next)
        verify(planningSessionService, never()).findCurrentPlan(any())
    }

    private fun dayOffer(minutes: Long = 30L, taskId: UUID = UUID.randomUUID()) =
        QuickAddState.AwaitingPlanDay(
            taskId = taskId,
            title = "Buy milk",
            minutes = minutes,
            sessionId = planSessionId,
            days = listOf("2026-06-11", "2026-06-12").map(LocalDate::parse),
            createdAt = clock.instant(),
        )

    @Test
    fun `picking a day then a time slots the task into the plan`() {
        whenever(planFinalizationService.addTaskToSession(any(), any(), any())).thenReturn(true)
        val taskId = UUID.randomUUID()
        val channel = channel()

        val afterDay = advance(
            dayOffer(minutes = 45L, taskId = taskId),
            ChannelInbound.Selection(QuickAddFlow.OPTION_PLAN_DAY + "2026-06-12"),
            channel,
        )
        val timeState = assertIs<QuickAddState.AwaitingPlanTime>(afterDay)
        assertEquals(LocalDate.parse("2026-06-12"), timeState.day)
        assertEquals(PlanTimeOfDay.entries, timeState.times)

        val done = advance(
            timeState,
            ChannelInbound.Selection(QuickAddFlow.OPTION_PLAN_TIME + "afternoon"),
            channel,
        )

        assertNull(done)
        verify(planFinalizationService).addTaskToSession(eq(userId), eq(planSessionId), check<AgreedPlanTask> {
            assertEquals(taskId, it.taskId)
            val slot = it.slots.single()
            assertEquals("2026-06-12T14:00:00Z", slot.startIso)
            assertEquals("2026-06-12T14:45:00Z", slot.endIso)
        })
        assertEquals(1.0, meterRegistry.counter("tasker.quickadd.plan", "result", "scheduled").count())
    }

    @Test
    fun `a time already past today is not offered`() {
        val channel = channel()

        // 10:00 UTC: the morning block is gone, the other two are still ahead.
        val next = advance(
            dayOffer(),
            ChannelInbound.Selection(QuickAddFlow.OPTION_PLAN_DAY + "2026-06-11"),
            channel,
        )

        val timeState = assertIs<QuickAddState.AwaitingPlanTime>(next)
        assertEquals(listOf(PlanTimeOfDay.AFTERNOON, PlanTimeOfDay.EVENING), timeState.times)
    }

    @Test
    fun `scheduling says so when no calendar invite can be delivered`() {
        whenever(planFinalizationService.addTaskToSession(any(), any(), any())).thenReturn(false)
        val channel = channel()
        val timeState = QuickAddState.AwaitingPlanTime(
            taskId = UUID.randomUUID(),
            title = "Buy milk",
            minutes = 30L,
            sessionId = planSessionId,
            day = LocalDate.parse("2026-06-12"),
            times = PlanTimeOfDay.entries,
            createdAt = clock.instant(),
        )

        advance(timeState, ChannelInbound.Selection(QuickAddFlow.OPTION_PLAN_TIME + "evening"), channel)

        val sent = channel.drain().filterIsInstance<ChannelMessage.Text>()
        assertEquals(2, sent.size)
        assertTrue(sent[1].text.isNotBlank())
    }

    @Test
    fun `declining the offer leaves the task in the backlog`() {
        val channel = channel()

        val next = advance(dayOffer(), ChannelInbound.Selection(QuickAddFlow.OPTION_PLAN_SKIP), channel)

        assertNull(next)
        verify(planFinalizationService, never()).addTaskToSession(any(), any(), any())
        assertEquals(1.0, meterRegistry.counter("tasker.quickadd.plan", "result", "declined").count())
    }

    @Test
    fun `typing instead of answering the offer starts a new capture`() {
        whenever(suggestionAgent.quickAddDraft(eq(userId), any(), any(), eq(false), eq(true), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(taskItem("Call the plumber"))))
        val channel = channel()

        val next = advance(dayOffer(), ChannelInbound.Text("call the plumber"), channel)

        // The task is already saved, so there is nothing to abandon: the offer just lapses.
        assertEquals("call the plumber", assertIs<QuickAddState.AwaitingConfirmation>(next).originalRequest)
        verify(planFinalizationService, never()).addTaskToSession(any(), any(), any())
        assertEquals(1.0, meterRegistry.counter("tasker.quickadd.plan", "result", "lapsed").count())
        assertEquals(1.0, meterRegistry.counter("tasker.quickadd.entry", "source", "unprompted").count())
    }

    @Test
    fun `a message that turns out not to be a capture still routes after a lapsed offer`() {
        whenever(suggestionAgent.quickAddDraft(eq(userId), any(), any(), eq(false), eq(true), anyOrNull()))
            .thenReturn(SuggestionOutcome.NotACapture(CaptureIntent.CURRENT))

        val entry = flow.handleInbound(userId, channel(), dayOffer(), ChannelInbound.Text("what's on today?"))

        val routed = assertIs<CaptureEntry.Routed>(entry)
        assertEquals(CaptureIntent.CURRENT, routed.intent)
        assertEquals("what's on today?", routed.text)
    }

    @Test
    fun `a capture on a given board drafts with that board's categories and saves there`() {
        // The web UI always has a board open, and it need not be the user's default one.
        val openBoardId = UUID.randomUUID()
        val openCategoryId = UUID.randomUUID()
        whenever(categoryService.getCategories(userId, openBoardId)).thenReturn(
            listOf(BacklogTaskCategory(openCategoryId, openBoardId, "Work", CategoryColor.MINT)),
        )
        val draft = CapturedItem.Task(TaskDraft(title = "Send report", categoryId = openCategoryId.toString()))
        whenever(suggestionAgent.quickAddDraft(eq(userId), eq("send report"), any(), eq(false), eq(false), eq(openBoardId)))
            .thenReturn(SuggestionOutcome.Draft(listOf(draft)))
        val created: BacklogTask = mock()
        whenever(created.title).thenReturn("Send report")
        whenever(created.id).thenReturn(UUID.randomUUID())
        whenever(backlogTaskService.createTask(eq(userId), eq(openBoardId), any())).thenReturn(created)
        val channel = BufferedConversationChannel(ChannelType.WEB, MarkdownMessageFormatter)

        val state = assertIs<QuickAddState.AwaitingConfirmation>(flow.begin(userId, channel, "send report", openBoardId))
        // The category survived validation, so it was checked against the open board's list.
        assertEquals(openCategoryId.toString(), (state.items.single() as CapturedItem.Task).draft.categoryId)
        // A hard break: Markdown would otherwise run the details into the title's line.
        assertEquals("➕ **Send report**  \n🗂 Work", (channel.drain().single() as ChannelMessage.Choice).prompt)

        val save = ChannelInbound.Selection(QuickAddFlow.OPTION_SAVE)
        assertNull(flow.handleInbound(userId, channel, state, save, openBoardId).stateOrNull())

        verify(backlogTaskService).createTask(eq(userId), eq(openBoardId), any())
        verify(boardMembershipService, never()).resolveDefaultBoard(any())
    }

    @Test
    fun `a channel without slash commands isn't pointed at the add command`() {
        whenever(suggestionAgent.quickAddDraft(any(), any(), any(), any(), any(), anyOrNull()))
            .thenReturn(SuggestionOutcome.Unparseable)
        val channel = BufferedConversationChannel(ChannelType.WEB)

        assertNull(flow.begin(userId, channel, "asdfgh"))

        val reply = assertIs<ChannelMessage.Text>(channel.drain().single())
        assertTrue("/add" !in reply.text)
    }

    /** A user with a default "Work" board, a "Home" board, and a "Team" board where a member opted out of AI. */
    private fun stubThreeBoards(): Triple<UUID, UUID, UUID> {
        val homeId = UUID.randomUUID()
        val homeCategoryId = UUID.randomUUID()
        val teamId = UUID.randomUUID()
        whenever(boardService.listBoardsForUser(userId)).thenReturn(
            listOf(
                BoardSummary(boardId, "Work", BoardRole.OWNER, Instant.EPOCH),
                BoardSummary(homeId, "Home", BoardRole.OWNER, Instant.EPOCH),
                BoardSummary(teamId, "Team", BoardRole.MEMBER, Instant.EPOCH),
            ),
        )
        whenever(aiAccessService.aiAllowedBoardIds(userId)).thenReturn(setOf(boardId, homeId))
        whenever(categoryService.getCategories(userId, homeId)).thenReturn(
            listOf(BacklogTaskCategory(homeCategoryId, homeId, "Errands", CategoryColor.PEACH)),
        )
        return Triple(homeId, homeCategoryId, teamId)
    }

    @Test
    fun `an item the user named a board for is shown and saved on that board`() {
        val (homeId, homeCategoryId, _) = stubThreeBoards()
        val milk = CapturedItem.Task(TaskDraft(title = "Buy milk", categoryId = homeCategoryId.toString(), boardId = homeId.toString()))
        val report = CapturedItem.Task(TaskDraft(title = "Send report", categoryId = categoryId.toString()))
        whenever(suggestionAgent.quickAddDraft(eq(userId), any(), any(), eq(false), eq(false), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(milk, report)))
        fun created(title: String): BacklogTask = mock {
            on { this.title } doReturn title
            on { id } doReturn UUID.randomUUID()
        }
        val createdMilk = created("Buy milk")
        val createdReport = created("Send report")
        whenever(backlogTaskService.createTask(eq(userId), eq(homeId), any())).thenReturn(createdMilk)
        whenever(backlogTaskService.createTask(eq(userId), eq(boardId), any())).thenReturn(createdReport)
        val channel = BufferedConversationChannel(ChannelType.WEB, MarkdownMessageFormatter)

        val state = assertIs<QuickAddState.AwaitingConfirmation>(flow.begin(userId, channel, "milk for home, and the report"))

        val (savedMilk, savedReport) = state.items.map { (it as CapturedItem.Task).draft }
        assertEquals(homeId.toString(), savedMilk.boardId)
        // Validated against Home's categories, not the capture board's.
        assertEquals(homeCategoryId.toString(), savedMilk.categoryId)
        assertNull(savedReport.boardId)
        val card = (channel.drain().single() as ChannelMessage.Choice).prompt
        assertTrue(card.contains("📋 Home  🗂 Errands"), card)
        assertTrue(card.contains("📋 Work  🗂 Groceries"), card)

        flow.handleInbound(userId, channel, state, ChannelInbound.Selection(QuickAddFlow.OPTION_SAVE))

        verify(usageLimitService).requireRoomForTasks(userId, homeId, 1)
        verify(backlogTaskService).createTask(eq(userId), eq(homeId), check { assertEquals("Buy milk", it.title) })
        verify(backlogTaskService).createTask(eq(userId), eq(boardId), check { assertEquals("Send report", it.title) })
        val added = channel.drain().filterIsInstance<ChannelMessage.Text>().first().text
        assertTrue(added.contains("Added to Work: **Send report**"), added)
        assertTrue(added.contains("Added to Home: **Buy milk**"), added)
    }

    @Test
    fun `a board the model may not route to falls back to the capture's board`() {
        val (_, _, teamId) = stubThreeBoards()
        val draft = CapturedItem.Task(TaskDraft(title = "Plan offsite", categoryId = null, boardId = teamId.toString()))
        val invented = CapturedItem.Task(TaskDraft(title = "Water plants", categoryId = null, boardId = "not-a-uuid"))
        whenever(suggestionAgent.quickAddDraft(eq(userId), any(), any(), eq(false), eq(false), anyOrNull()))
            .thenReturn(SuggestionOutcome.Draft(listOf(draft, invented)))
        val channel = BufferedConversationChannel(ChannelType.WEB, MarkdownMessageFormatter)

        val state = assertIs<QuickAddState.AwaitingConfirmation>(flow.begin(userId, channel, "offsite for team"))

        assertTrue(state.items.all { it.boardId == null })
        assertTrue(state.items.all { (it as CapturedItem.Task).draft.categoryId == categoryId.toString() })
        val card = (channel.drain().single() as ChannelMessage.Choice).prompt
        assertTrue(!card.contains("Team"), card)
        verify(categoryService, never()).getCategories(userId, teamId)
    }

    @Test
    fun `a single-board user's card and confirmation don't name the board`() {
        whenever(boardService.listBoardsForUser(userId)).thenReturn(listOf(BoardSummary(boardId, "Work", BoardRole.OWNER, Instant.EPOCH)))
        val state = QuickAddState.AwaitingConfirmation(
            items = listOf(taskItem("Buy milk")),
            originalRequest = "milk",
            clarifications = emptyList(),
            createdAt = clock.instant(),
        )
        val created: BacklogTask = mock {
            on { title } doReturn "Buy milk"
            on { id } doReturn UUID.randomUUID()
        }
        whenever(backlogTaskService.createTask(eq(userId), eq(boardId), any())).thenReturn(created)
        val channel = channel()

        advance(state, ChannelInbound.Selection(QuickAddFlow.OPTION_SAVE), channel)

        val added = channel.drain().filterIsInstance<ChannelMessage.Text>().first().text
        assertTrue(added.startsWith("Added: "), added)
        assertTrue(!added.contains("Work"), added)
    }
}
