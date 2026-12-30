package dev.itayp.tasker.planning

import dev.itayp.tasker.ai.AiConversationManager
import dev.itayp.tasker.ai.AiModelRole
import dev.itayp.tasker.ai.AiModelSelection
import dev.itayp.tasker.ai.ConversationConfig
import dev.itayp.tasker.ai.RequestedToolCall
import dev.itayp.tasker.ai.TurnOutcome
import dev.itayp.nescioquid.openrouter.tool.AiTool
import dev.itayp.nescioquid.openrouter.tool.ToolKind
import dev.itayp.nescioquid.openrouter.tool.ToolRegistry
import dev.itayp.tasker.channel.ChannelInbound
import dev.itayp.tasker.channel.ChannelMessage
import dev.itayp.tasker.channel.ChoiceOption
import dev.itayp.tasker.channel.ConversationChannel
import dev.itayp.tasker.channel.MessageFormatter
import dev.itayp.tasker.planning.dto.AgreedPlan
import dev.itayp.tasker.service.AppendContextResult
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.UserSettingsService
import com.fasterxml.jackson.annotation.JsonProperty
import org.slf4j.LoggerFactory
import org.springframework.context.MessageSource
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Drives the weekly planning interaction. State machine:
 *
 *   START → AWAITING_CAPACITY → [AWAITING_HELPER_REPLY] → [AWAITING_RECONCILE_REPLY]
 *         → CONVERSING ↔ AWAITING_INTERACTIVE_REPLY → [AWAITING_CONTEXT_PROPOSAL_REPLY] → DONE
 *
 * AWAITING_HELPER_REPLY is the stuck-task helper ([StuckTaskHelper], issue #232): at most one task,
 * rarely, asked about before the reconcile sweep. AWAITING_RECONCILE_REPLY is that sweep over last
 * week's unfinished tasks. Both are deterministic, with no LLM call.
 *
 * The optional AWAITING_CONTEXT_PROPOSAL_REPLY step runs only when `submit_plan` carried a
 * `context_suggestion`: an orchestrator-owned accept/reject Choice for adding a durable fact to the
 * user's context block. The plan is already committed by then, so the answer only affects the block.
 *
 * The model speaks via tools (`say`, `ask_choice`, `submit_plan`); the orchestrator
 * dispatches each call by [ToolKind], renders channel messages, queues interactive
 * questions, and decides when to re-invoke the model. See `docs/PLANNING-FLOW.md`.
 */
@Service
class WeeklyPlanningOrchestrator(
    private val planningSessionService: PlanningSessionService,
    private val planFinalizationService: PlanFinalizationService,
    private val promptAssembler: WeeklyPlanningPromptAssembler,
    private val aiConversationManager: AiConversationManager,
    private val planSubmissionInbox: PlanSubmissionInbox,
    private val planningToolContext: PlanningToolContext,
    private val plannedTaskService: PlannedTaskService,
    private val reconciliationService: PlanningReconciliationService,
    private val backlogTaskService: BacklogTaskService,
    private val toolRegistry: ToolRegistry,
    private val objectMapper: ObjectMapper,
    private val messageSource: MessageSource,
    private val userSettingsService: UserSettingsService,
    private val plannerTaskSelector: PlannerTaskSelector,
    private val recapRenderer: PlanRecapRenderer,
    private val stuckTaskHelper: StuckTaskHelper,
    private val clock: Clock,
    private val modelSelection: AiModelSelection,
) {
    private val log = LoggerFactory.getLogger(WeeklyPlanningOrchestrator::class.java)
    private val state = ConcurrentHashMap<UUID, OrchestratorState>()

    /**
     * Opens a planning session for [weekStart] and asks the capacity question.
     *
     * Refuses with [NoPlannableTasksException] when the backlog holds nothing the planner could
     * work with. Guarding here rather than at the controller covers all three entry points — the
     * web drawer, the Telegram weekly cron and dev planning — so none of them can burn an AI call
     * planning an empty slate. The SPA greys its start buttons off the same count
     * (`plannableTaskCount` on `GET /api/v1/planning/entry`); this is the backstop for a stale
     * client, and for the cron, which has no client at all.
     */
    fun start(userId: UUID, channel: ConversationChannel, weekStart: LocalDate): UUID {
        val today = LocalDate.ofInstant(clock.instant(), resolveZone(userId))
        if (plannerTaskSelector.countCandidates(userId, today) == 0) {
            throw NoPlannableTasksException()
        }
        val session = planningSessionService.startSession(userId, weekStart)
        val sessionId = session.id
        if (state[sessionId] != null) return sessionId

        state[sessionId] = OrchestratorState(
            phase = Phase.AWAITING_CAPACITY,
            userId = userId,
            conversationId = null,
            capacityHint = null,
            weekStart = weekStart,
        )
        val settings = userSettingsService.getOrCreate(userId)
        val locale = Locale.forLanguageTag(settings.preferredLanguage)
        val prompt = buildCapacityPrompt(weekStart, locale, channel.formatter)
        // The kickoff send is the one step here that can fail for reasons outside the app: the
        // weekly cron pushes to Telegram, and a chat the user never opened answers "chat not
        // found". Roll the session back rather than leaving an ACTIVE row nobody can ever reply
        // to — an orphan one suppresses the web drawer's completed plan for *other* weeks, since
        // `WebPlanningController.entry` only looks for a finalized plan when no session is active.
        try {
            channel.send(ChannelMessage.Choice(
                prompt = prompt,
                options = buildCapacityOptions(locale),
            ))
        } catch (e: Exception) {
            state.remove(sessionId)
            runCatching { planningSessionService.abandonSession(userId, sessionId) }.onFailure {
                log.warn("Could not abandon planning session {} after a failed kickoff", sessionId, it)
            }
            throw e
        }
        return sessionId
    }

    fun handleInbound(sessionId: UUID, inbound: ChannelInbound, channel: ConversationChannel): Phase {
        val current = state[sessionId]
            ?: throw IllegalStateException("No active orchestrator state for session $sessionId")
        return when (current.phase) {
            Phase.AWAITING_CAPACITY -> handleCapacityReply(sessionId, current, inbound, channel)
            Phase.AWAITING_HELPER_REPLY -> handleHelperReply(sessionId, current, inbound, channel)
            Phase.AWAITING_RECONCILE_REPLY -> handleReconcileReply(sessionId, current, inbound, channel)
            Phase.CONVERSING -> {
                val text = inboundAsText(inbound)
                val outcome = channel.whileWorking { aiConversationManager.sendMessage(current.conversationId!!, text) }
                processOutcome(sessionId, outcome, channel)
                state[sessionId]?.phase ?: Phase.DONE
            }
            Phase.AWAITING_INTERACTIVE_REPLY -> handleInteractiveReply(sessionId, current, inbound, channel)
            Phase.AWAITING_CONTEXT_PROPOSAL_REPLY -> handleContextProposalReply(sessionId, current, inbound, channel)
            Phase.DONE -> Phase.DONE
        }
    }

    /**
     * Starts a revise-in-place conversation for an already-COMPLETED session. Reuses the
     * session id (and its week) so a subsequent [finalizeSubmission] hits the [revisePlan]
     * branch and updates the existing plan in place. Skips capacity entry — revise mode is
     * about editing the current plan, not building a new one.
     *
     * [instruction] is the message that got the user here when they never typed `/plan` — "move my
     * gym session to Thursday" is already the change they want, so it rides along with the kickoff
     * rather than being retyped (`docs/FREE-TEXT-CAPTURE.md` D3a). Only revision takes one: a fresh
     * session opens on a capacity question, which has no slot to seed.
     */
    fun startRevision(
        userId: UUID,
        sessionId: UUID,
        channel: ConversationChannel,
        instruction: String? = null,
    ): UUID {
        val session = planningSessionService.findById(userId, sessionId)
            ?: throw NoSuchElementException("Planning session $sessionId not found")
        check(session.status == PlanningSessionStatus.COMPLETED) {
            "Cannot revise session $sessionId in status ${session.status}"
        }
        val planned = plannedTaskService.findForSession(userId, sessionId)
        val closedToAi = backlogTaskService.findIdsClosedToAi(userId, planned.map { it.taskId })
        val (withheld, currentTasks) = planned.partition { it.taskId in closedToAi }
        val systemPrompt = promptAssembler.assembleRevisionSystemPrompt(
            userId, session, currentTasks, withheld.flatMap { it.slots }, channel.formatter,
        )
        log.trace("Weekly planning REVISE system prompt for session {}:\n{}", sessionId, systemPrompt)

        val conversationId = aiConversationManager.startConversation(
            userId = userId,
            config = ConversationConfig(
                conversationType = CONVERSATION_TYPE,
                model = modelSelection.model(AiModelRole.WEEKLY_PLANNING),
                temperature = 0.3,
                systemPrompt = systemPrompt,
            ),
        )

        state[sessionId] = OrchestratorState(
            phase = Phase.CONVERSING,
            userId = userId,
            conversationId = conversationId,
            capacityHint = null,
            withheldTaskIds = closedToAi,
        )

        val kickoff = buildString {
            append(promptAssembler.renderReviseKickoff().trim())
            instruction?.trim()?.takeIf { it.isNotBlank() }?.let {
                append("\n\nHere is what I want to change, in my own words:\n\n").append(it)
            }
        }
        val outcome = channel.whileWorking { aiConversationManager.sendMessage(conversationId, kickoff) }
        processOutcome(sessionId, outcome, channel)
        return sessionId
    }

    fun phase(sessionId: UUID): Phase? = state[sessionId]?.phase

    /**
     * True while a conversation on [sessionId] can still submit a plan: from the capacity question
     * until `submit_plan` lands. Not after (a pending context proposal no longer touches the plan),
     * and not for a session this instance holds no state for (after a restart, its conversation can
     * never finalize — [finalizeSubmission] needs that state).
     */
    fun hasLiveConversation(sessionId: UUID): Boolean =
        when (state[sessionId]?.phase) {
            null, Phase.DONE, Phase.AWAITING_CONTEXT_PROPOSAL_REPLY -> false
            else -> true
        }

    /** The AI conversation backing this session, or null before the capacity reply creates one. */
    fun conversationId(sessionId: UUID): UUID? = state[sessionId]?.conversationId

    /**
     * Rebuilds the capacity question for a session still in [Phase.AWAITING_CAPACITY], so a web
     * client that reloaded before answering can re-render it (the capacity prompt isn't part of the
     * AI conversation, so it can't be reconstructed from stored messages). Returns null otherwise.
     */
    fun capacityChoice(sessionId: UUID, formatter: MessageFormatter): ChannelMessage.Choice? {
        val current = state[sessionId] ?: return null
        if (current.phase != Phase.AWAITING_CAPACITY) return null
        val weekStart = planningSessionService.findById(current.userId, sessionId)?.weekStart ?: return null
        val locale = userSettingsService.getLocale(current.userId)
        return ChannelMessage.Choice(
            prompt = buildCapacityPrompt(weekStart, locale, formatter),
            options = buildCapacityOptions(locale),
        )
    }

    fun abandon(userId: UUID, sessionId: UUID) {
        // A revise session reuses a COMPLETED session id; abandoning it should drop the
        // in-memory conversation state but never downgrade the persisted plan to ABANDONED.
        val session = planningSessionService.findById(userId, sessionId)
        if (session != null && session.status == PlanningSessionStatus.ACTIVE) {
            planningSessionService.abandonSession(userId, sessionId)
        }
        state.remove(sessionId)
    }

    // ── Capacity -------------------------------------------------------------------------

    private fun handleCapacityReply(
        sessionId: UUID,
        current: OrchestratorState,
        inbound: ChannelInbound,
        channel: ConversationChannel,
    ): Phase {
        val capacity = when (inbound) {
            is ChannelInbound.Selection -> {
                val label = CAPACITY_EN_LABELS[inbound.optionId] ?: inbound.optionId
                inbound.freeText?.let { "$label ($it)" } ?: label
            }
            is ChannelInbound.Text -> inbound.text
            // The planner takes no attachments — TelegramChannel declines media during a session —
            // so this and the Media branches below only degrade to whatever text came alongside.
            is ChannelInbound.Media -> inbound.caption.orEmpty()
        }

        val weekStart = current.weekStart
            ?: planningSessionService.findById(current.userId, sessionId)?.weekStart
            ?: error("Planning session $sessionId is missing weekStart")
        val withCapacity = current.copy(capacityHint = capacity, weekStart = weekStart)

        val unfinished = reconciliationService.findUnfinishedTasks(current.userId, weekStart)

        // The stuck-task helper goes first: a task it asks about is left out of the sweep below, so
        // the user isn't asked about the same task twice. Best-effort, so a failure here never blocks
        // planning.
        val today = LocalDate.ofInstant(clock.instant(), resolveZone(current.userId))
        val capacityOptionId = (inbound as? ChannelInbound.Selection)?.optionId
        val helper = runCatching {
            stuckTaskHelper.offer(current.userId, today, capacityOptionId, unfinished, channel.formatter)
        }.onFailure { log.warn("Stuck-task helper failed for session {}; skipping it", sessionId, it) }.getOrNull()
        if (helper != null) {
            state[sessionId] = withCapacity.copy(phase = Phase.AWAITING_HELPER_REPLY, pendingHelper = helper)
            channel.send(helper.message)
            return Phase.AWAITING_HELPER_REPLY
        }
        return startReconcile(sessionId, withCapacity, unfinished, channel)
    }

    /**
     * Pre-session reconciliation: sweeps last week's unfinished tasks before the AI kicks in. No LLM
     * here — a deterministic multiple-choice queue owned by the orchestrator.
     */
    private fun startReconcile(
        sessionId: UUID,
        current: OrchestratorState,
        unfinished: List<UnfinishedPlannedTask>,
        channel: ConversationChannel,
    ): Phase {
        if (unfinished.isEmpty()) {
            return beginConversation(sessionId, current, channel)
        }
        val locale = userSettingsService.getLocale(current.userId)
        val queue = unfinished.map { buildReconcileItem(it, locale, channel.formatter) }
        log.debug("Session {}: reconciling {} unfinished task(s) before planning", sessionId, queue.size)
        state[sessionId] = current.copy(
            phase = Phase.AWAITING_RECONCILE_REPLY,
            pendingReconcile = queue,
        )
        channel.send(queue.first().message)
        return Phase.AWAITING_RECONCILE_REPLY
    }

    /**
     * Starts the AI planning conversation once capacity is known and any reconciliation sweep has
     * drained. Threads the carried-over tasks (from reconciliation) into both the system prompt and
     * the kickoff so the assistant leads with them.
     */
    private fun beginConversation(
        sessionId: UUID,
        current: OrchestratorState,
        channel: ConversationChannel,
    ): Phase {
        val weekStart = current.weekStart ?: error("Session $sessionId reached conversation without a weekStart")
        val capacity = current.capacityHint ?: "Not stated."
        val systemPrompt = promptAssembler.assembleSystemPrompt(
            current.userId, capacity, weekStart, channel.formatter, current.carriedOver, current.helperOutcome,
        )
        log.trace("Weekly planning system prompt for session {}:\n{}", sessionId, systemPrompt)

        val conversationId = aiConversationManager.startConversation(
            userId = current.userId,
            config = ConversationConfig(
                conversationType = CONVERSATION_TYPE,
                model = modelSelection.model(AiModelRole.WEEKLY_PLANNING),
                temperature = 0.3,
                systemPrompt = systemPrompt,
            ),
        )

        state[sessionId] = current.copy(
            phase = Phase.CONVERSING,
            conversationId = conversationId,
            pendingReconcile = emptyList(),
        )

        val kickoff = promptAssembler.renderKickoff(capacity, current.carriedOver, current.helperOutcome).trim()
        val outcome = channel.whileWorking { aiConversationManager.sendMessage(conversationId, kickoff) }
        processOutcome(sessionId, outcome, channel)
        return state[sessionId]?.phase ?: Phase.DONE
    }

    // ── Stuck-task helper (issue #232) -------------------------------------------------------

    private fun handleHelperReply(
        sessionId: UUID,
        current: OrchestratorState,
        inbound: ChannelInbound,
        channel: ConversationChannel,
    ): Phase {
        val helper = checkNotNull(current.pendingHelper) { "AWAITING_HELPER_REPLY without a helper for $sessionId" }
        return when (val reply = stuckTaskHelper.answer(current.userId, helper, inbound, channel.formatter)) {
            is HelperReply.Next -> {
                state[sessionId] = current.copy(pendingHelper = reply.state)
                channel.send(reply.state.message)
                Phase.AWAITING_HELPER_REPLY
            }
            is HelperReply.Finished -> {
                reply.ack?.let { channel.send(ChannelMessage.Text(it)) }
                val outcome = reply.outcome
                val task = outcome.task
                // "Just been busy" is a plain carry-over. So is "keep it as is" for a task from last
                // week's plan, since the helper took that task's reconcile question.
                val carry = outcome is HelperOutcome.JustBusy || (outcome is HelperOutcome.KeptAsIs && task.inReconcile)
                val next = current.copy(
                    pendingHelper = null,
                    helperOutcome = outcome as? HelperOutcome.NeedsPlanner,
                    carriedOver = if (carry) current.carriedOver + task.asCarryOver() else current.carriedOver,
                )
                val weekStart = current.weekStart ?: error("Session $sessionId is missing weekStart")
                val unfinished = reconciliationService.findUnfinishedTasks(current.userId, weekStart)
                    .filter { it.taskId != task.taskId }
                startReconcile(sessionId, next, unfinished, channel)
            }
        }
    }

    /**
     * Re-renders the helper's question when the session is waiting on it, so a reloaded web client can
     * continue (like [pendingReconcileChoice]). Returns null in any other phase.
     */
    fun pendingHelperChoice(sessionId: UUID): ChannelMessage.Choice? {
        val current = state[sessionId] ?: return null
        if (current.phase != Phase.AWAITING_HELPER_REPLY) return null
        return current.pendingHelper?.message
    }

    // ── Reconciliation (pre-session sweep of last week's unfinished tasks) ----------------

    private fun handleReconcileReply(
        sessionId: UUID,
        current: OrchestratorState,
        inbound: ChannelInbound,
        channel: ConversationChannel,
    ): Phase {
        val pending = current.pendingReconcile.toMutableList()
        check(pending.isNotEmpty()) { "AWAITING_RECONCILE_REPLY with empty queue for $sessionId" }
        val head = pending.removeAt(0)

        val action = when (inbound) {
            is ChannelInbound.Selection -> inbound.optionId
            // Free text at a fixed-choice question: leave the task in the backlog (the safe no-op).
            is ChannelInbound.Text, is ChannelInbound.Media -> RECONCILE_QUEUE
        }
        val carriedOver = current.carriedOver.toMutableList()
        applyReconcileAction(current.userId, head, action, carriedOver)

        val next = current.copy(pendingReconcile = pending, carriedOver = carriedOver)
        if (pending.isNotEmpty()) {
            state[sessionId] = next
            channel.send(pending.first().message)
            return Phase.AWAITING_RECONCILE_REPLY
        }
        return beginConversation(sessionId, next, channel)
    }

    private fun applyReconcileAction(
        userId: UUID,
        item: ReconcileItem,
        action: String,
        carriedOver: MutableList<UnfinishedPlannedTask>,
    ) {
        when (action) {
            RECONCILE_DONE -> backlogTaskService.markDone(userId, item.taskId)
            RECONCILE_ARCHIVE -> backlogTaskService.archive(userId, item.taskId)
            RECONCILE_CARRY -> carriedOver.add(UnfinishedPlannedTask(item.taskId, item.title))
            // RECONCILE_QUEUE and anything unexpected: leave the task as-is in the backlog.
            else -> Unit
        }
        log.debug("Reconciled planned task {} with action '{}'", item.taskId, action)
    }

    private fun buildReconcileItem(
        task: UnfinishedPlannedTask,
        locale: Locale,
        formatter: MessageFormatter,
    ): ReconcileItem {
        val prompt = messageSource.getMessage(
            "planning.reconcile.question", arrayOf(formatter.bold(task.title)), locale,
        )
        val options = listOf(
            ChoiceOption(RECONCILE_DONE, messageSource.getMessage("planning.reconcile.option.done", null, locale)),
            ChoiceOption(RECONCILE_CARRY, messageSource.getMessage("planning.reconcile.option.carry", null, locale)),
            ChoiceOption(RECONCILE_QUEUE, messageSource.getMessage("planning.reconcile.option.queue", null, locale)),
            ChoiceOption(RECONCILE_ARCHIVE, messageSource.getMessage("planning.reconcile.option.archive", null, locale)),
        )
        return ReconcileItem(task.taskId, task.title, ChannelMessage.Choice(prompt, options), options)
    }

    /**
     * Re-renders the reconciliation question currently awaiting an answer, so a web client that
     * reloaded mid-sweep can re-show it (like [capacityChoice], these questions aren't part of the AI
     * transcript). The stored message already has the channel's formatting baked in. Returns null when
     * the session isn't in the reconciliation phase.
     */
    fun pendingReconcileChoice(sessionId: UUID): ChannelMessage.Choice? {
        val current = state[sessionId] ?: return null
        if (current.phase != Phase.AWAITING_RECONCILE_REPLY) return null
        return current.pendingReconcile.firstOrNull()?.message
    }

    // ── Turn outcome dispatch ------------------------------------------------------------

    private fun processOutcome(
        sessionId: UUID,
        outcome: TurnOutcome,
        channel: ConversationChannel,
        emptyTurnRetried: Boolean = false,
        malformedCallRetried: Boolean = false,
    ) {
        when (outcome) {
            is TurnOutcome.TextReply -> {
                if (outcome.text.isNotBlank()) {
                    log.warn("Model emitted plain text instead of using a tool. Falling back to render as text.")
                    channel.send(ChannelMessage.Text(outcome.text))
                }
                markConversing(sessionId)
            }
            is TurnOutcome.ToolCalls -> dispatchToolCalls(sessionId, outcome.calls, channel, malformedCallRetried)
            is TurnOutcome.Empty -> handleEmptyTurn(sessionId, outcome, channel, emptyTurnRetried, malformedCallRetried)
        }
    }

    /**
     * Recovers from a turn the model answered with nothing at all (see [TurnOutcome.Empty]).
     *
     * Retried once. A plain empty turn is a provider-side, transient failure, and because nothing was
     * appended to the transcript the retry re-issues the identical request. A malformed tool call is
     * the model's own mistake, which an identical request tends to reproduce, so that retry carries a
     * one-off note telling the model to fix the call. If it happens again, the session
     * must still say *something* — every channel here is a conversation the user is waiting on, and
     * the web drawer in particular renders a turn that buffered no messages as pure silence, with
     * no affordance to recover. The session stays open, so any reply resumes it.
     */
    private fun handleEmptyTurn(
        sessionId: UUID,
        outcome: TurnOutcome.Empty,
        channel: ConversationChannel,
        alreadyRetried: Boolean,
        malformedCallRetried: Boolean,
    ) {
        val current = state[sessionId]
        val conversationId = current?.conversationId
        if (!alreadyRetried && conversationId != null) {
            log.warn(
                "Empty model turn for session {} (malformedToolCall={}); retrying once",
                sessionId, outcome.malformedToolCall,
            )
            val retry = channel.whileWorking {
                if (outcome.malformedToolCall) {
                    aiConversationManager.continueAfterMalformedToolCall(conversationId)
                } else {
                    aiConversationManager.continueConversation(conversationId)
                }
            }
            processOutcome(sessionId, retry, channel, emptyTurnRetried = true, malformedCallRetried = malformedCallRetried)
            return
        }
        log.warn("Empty model turn for session {} (retried={}); telling the user", sessionId, alreadyRetried)
        if (current != null) {
            val locale = userSettingsService.getLocale(current.userId)
            channel.send(ChannelMessage.Text(messageSource.getMessage("planning.empty_turn", null, locale)))
        }
        markConversing(sessionId)
    }

    /**
     * [malformedCallRetried] bounds the self-correction loop for interactive calls whose arguments
     * don't parse: the first one is answered with an error result and the model is re-invoked to
     * fix it; a second within the same user turn ends the turn with a fallback message instead.
     */
    private fun dispatchToolCalls(
        sessionId: UUID,
        calls: List<RequestedToolCall>,
        channel: ConversationChannel,
        malformedCallRetried: Boolean,
    ) {
        val current = state[sessionId] ?: error("No orchestrator state for session $sessionId")
        val conversationId = current.conversationId
            ?: error("No conversation id for session $sessionId")

        val pending = mutableListOf<PendingInteractive>()
        var dataLookupRan = false
        var malformedInteractive = false
        var sayRendered = false

        log.debug("Dispatching {} tool call(s) for session {}: {}", calls.size, sessionId, calls.map { it.name })

        planSubmissionInbox.begin()
        planningToolContext.begin(current.userId, resolveZone(current.userId))
        try {
            for (call in calls) {
                val tool = toolRegistry.get(call.name)
                channel.logToolCall(call.name, call.arguments)
                if (tool == null) {
                    log.warn("Model called unknown tool: {}", call.name)
                    aiConversationManager.recordToolResult(
                        conversationId, call.id, call.name,
                        """{"error":"unknown tool"}""",
                    )
                    continue
                }
                when (tool.kind) {
                    ToolKind.ONE_WAY_OUTPUT -> {
                        if (call.name == SAY_TOOL_NAME) sayRendered = true
                        handleOneWay(conversationId, call, tool, channel)
                    }
                    ToolKind.INTERACTIVE_INPUT -> {
                        val parsed = parseInteractive(call)
                        if (parsed != null) {
                            pending.add(parsed)
                        } else {
                            // Every tool call needs a result before the next model call, and an
                            // explicit error gives the model something to correct against.
                            aiConversationManager.recordToolResult(
                                conversationId, call.id, call.name, INVALID_ASK_CHOICE_RESULT,
                            )
                            malformedInteractive = true
                        }
                    }
                    ToolKind.DATA_LOOKUP -> {
                        val result = runCatching { tool.execute(call.arguments) }
                            .getOrElse { e ->
                                log.error("Tool ${call.name} threw", e)
                                """{"error":"${e.message}"}"""
                            }
                        aiConversationManager.recordToolResult(conversationId, call.id, call.name, result)
                        dataLookupRan = true
                    }
                }
            }
        } finally {
            planningToolContext.clear()
            val submissions = planSubmissionInbox.drain()
            if (submissions.isNotEmpty()) finalizeSubmission(sessionId, submissions.last())
        }

        if (state[sessionId]?.phase == Phase.DONE) {
            // submit_plan carries its own farewell; render it unless the model already spoke via `say`.
            if (!sayRendered) renderClosingMessage(sessionId, channel)
            // If the model proposed a context-block addition, ask the user to accept/reject it before
            // the session truly ends. The plan is already committed; this only affects the context block.
            maybeAskContextProposal(sessionId, channel)
            return
        }

        if (pending.isNotEmpty()) {
            state[sessionId] = state[sessionId]!!.copy(
                phase = Phase.AWAITING_INTERACTIVE_REPLY,
                pendingInteractive = pending,
            )
            // Render the FIRST pending question now; the rest stay queued until earlier ones resolve.
            channel.send(pending.first().message)
            return
        }

        if (malformedInteractive && malformedCallRetried) {
            log.warn("Model repeated malformed interactive call for session {}; telling the user", sessionId)
            val locale = userSettingsService.getLocale(current.userId)
            channel.send(ChannelMessage.Text(messageSource.getMessage("planning.empty_turn", null, locale)))
            markConversing(sessionId)
            return
        }

        if (dataLookupRan || malformedInteractive) {
            val nextOutcome = channel.whileWorking { aiConversationManager.continueConversation(conversationId) }
            processOutcome(
                sessionId, nextOutcome, channel,
                malformedCallRetried = malformedCallRetried || malformedInteractive,
            )
            return
        }

        // Only one-way calls fired (or nothing actionable). Wait for next user inbound.
        markConversing(sessionId)
    }

    private fun handleOneWay(
        conversationId: UUID,
        call: RequestedToolCall,
        tool: AiTool,
        channel: ConversationChannel,
    ) {
        when (call.name) {
            SAY_TOOL_NAME -> renderSay(call, channel)
            // submit_plan and any other one-way tools — execute() encapsulates the side effect.
            else -> Unit
        }
        val ack = runCatching { tool.execute(call.arguments) }
            .getOrElse { e ->
                log.error("One-way tool ${call.name} threw", e)
                """{"error":"${e.message}"}"""
            }
        aiConversationManager.recordToolResult(conversationId, call.id, call.name, ack)
    }

    /**
     * Renders the farewell carried on the submitted plan. If the model left [AgreedPlan.message]
     * blank, falls back to a generic acknowledgement plus the plan as stored, so a finalized session
     * is never silent.
     */
    private fun renderClosingMessage(sessionId: UUID, channel: ConversationChannel) {
        val current = state[sessionId]
        val plan = current?.agreedPlan
        if (plan == null) {
            log.warn("No agreed plan to render closing message for session {}", sessionId)
            return
        }
        val message = plan.message?.takeIf { it.isNotBlank() } ?: run {
            log.warn("Finalized session {} has no closing message; rendering the stored plan instead", sessionId)
            val session = planningSessionService.findById(current.userId, sessionId) ?: return
            val locale = userSettingsService.getLocale(current.userId)
            messageSource.getMessage(
                "planning.closing.fallback",
                arrayOf<Any>(recapRenderer.render(session, channel.formatter)),
                locale,
            )
        }
        channel.send(ChannelMessage.Text(message))
    }

    private fun renderSay(call: RequestedToolCall, channel: ConversationChannel) {
        val parsed = runCatching { objectMapper.readValue(call.arguments, SayArgs::class.java) }
            .getOrElse {
                log.warn("Failed to parse say args: {}", it.message)
                return
            }
        val completions = parsed.suggestedReplies?.takeIf { channel.capabilities.supportsAutocompletions }
            ?: emptyList()
        channel.send(ChannelMessage.Text(parsed.text, completions))
    }

    /** Null when the arguments don't match [AskChoiceArgs] — the model sent a shape the schema doesn't allow. */
    private fun parseInteractive(call: RequestedToolCall): PendingInteractive? {
        val parsed = runCatching { objectMapper.readValue(call.arguments, AskChoiceArgs::class.java) }
            .getOrElse {
                // Class name only: Jackson's message can quote argument values, which are user content.
                log.warn("Malformed {} arguments ({})", call.name, it.javaClass.simpleName)
                return null
            }
        val options = parsed.options.map { ChoiceOption(it.id, it.label) }
        return PendingInteractive(
            toolCallId = call.id,
            toolName = call.name,
            message = ChannelMessage.Choice(parsed.prompt, options),
            options = options,
        )
    }

    // ── Interactive replies --------------------------------------------------------------

    private fun handleInteractiveReply(
        sessionId: UUID,
        current: OrchestratorState,
        inbound: ChannelInbound,
        channel: ConversationChannel,
    ): Phase {
        val pending = current.pendingInteractive.toMutableList()
        check(pending.isNotEmpty()) { "AWAITING_INTERACTIVE_REPLY with empty queue for $sessionId" }
        val head = pending.removeAt(0)
        val conversationId = current.conversationId!!

        val (resultJson, isEscape) = bindInbound(head, inbound)
        aiConversationManager.recordToolResult(conversationId, head.toolCallId, head.toolName, resultJson)

        if (isEscape) {
            // Drop the rest of the queue, mark each as skipped, and re-invoke immediately.
            for (skipped in pending) {
                aiConversationManager.recordToolResult(
                    conversationId, skipped.toolCallId, skipped.toolName,
                    """{"skipped":true,"reason":"user opted out earlier in the queue"}""",
                )
            }
            state[sessionId] = current.copy(phase = Phase.CONVERSING, pendingInteractive = emptyList())
            val outcome = channel.whileWorking { aiConversationManager.continueConversation(conversationId) }
            processOutcome(sessionId, outcome, channel)
            return state[sessionId]?.phase ?: Phase.DONE
        }

        if (pending.isEmpty()) {
            state[sessionId] = current.copy(phase = Phase.CONVERSING, pendingInteractive = emptyList())
            val outcome = channel.whileWorking { aiConversationManager.continueConversation(conversationId) }
            processOutcome(sessionId, outcome, channel)
        } else {
            state[sessionId] = current.copy(pendingInteractive = pending)
            channel.send(pending.first().message)
        }
        return state[sessionId]?.phase ?: Phase.DONE
    }

    private fun bindInbound(head: PendingInteractive, inbound: ChannelInbound): Pair<String, Boolean> {
        val (choiceId, label, freeText) = when (inbound) {
            is ChannelInbound.Selection -> {
                val matched = head.options.firstOrNull { it.id == inbound.optionId }
                Triple(inbound.optionId, matched?.label, inbound.freeText)
            }
            is ChannelInbound.Text -> Triple(null, null, inbound.text)
            is ChannelInbound.Media -> Triple(null, null, inbound.caption.orEmpty())
        }
        val isEscape = choiceId == ESCAPE_OPTION_ID
        val payload = mapOf(
            "choice_id" to choiceId,
            "label" to label,
            "free_text" to freeText,
        )
        return objectMapper.writeValueAsString(payload) to isEscape
    }

    // ── Context-block proposal (post-finalize "want me to remember this?") ---------------

    /**
     * After a plan is finalized, if the model proposed a durable fact for the user's context block,
     * emit a deterministic accept/reject [ChannelMessage.Choice] and park the session in
     * [Phase.AWAITING_CONTEXT_PROPOSAL_REPLY]. No LLM round-trip — the orchestrator owns this question,
     * like the capacity and reconciliation prompts. A no-op (session stays DONE) when there's no
     * suggestion.
     */
    private fun maybeAskContextProposal(sessionId: UUID, channel: ConversationChannel) {
        val current = state[sessionId] ?: return
        val suggestion = current.agreedPlan?.contextSuggestion?.takeIf { it.isNotBlank() } ?: return
        log.debug("Session {}: assistant proposed a context-block addition; asking user", sessionId)
        val locale = userSettingsService.getLocale(current.userId)
        state[sessionId] = current.copy(
            phase = Phase.AWAITING_CONTEXT_PROPOSAL_REPLY,
            pendingContextProposal = suggestion,
        )
        channel.send(buildContextProposalChoice(suggestion, locale, channel.formatter))
    }

    private fun handleContextProposalReply(
        sessionId: UUID,
        current: OrchestratorState,
        inbound: ChannelInbound,
        channel: ConversationChannel,
    ): Phase {
        val suggestion = current.pendingContextProposal
        val locale = userSettingsService.getLocale(current.userId)
        // A fixed accept/reject question: only the explicit "accept" option adds the note. A decline
        // or any free text is the safe no-op (mirrors the reconciliation queue's handling).
        val accepted = inbound is ChannelInbound.Selection && inbound.optionId == CONTEXT_PROPOSAL_ACCEPT

        val ackKey = when {
            !accepted -> "planning.context_proposal.declined"
            suggestion.isNullOrBlank() -> "planning.context_proposal.declined"
            else -> when (userSettingsService.appendToContextBlock(current.userId, suggestion)) {
                AppendContextResult.APPENDED -> "planning.context_proposal.accepted"
                AppendContextResult.FULL -> "planning.context_proposal.full"
                AppendContextResult.NO_OP -> "planning.context_proposal.declined"
            }
        }
        log.debug("Session {}: context proposal resolved (accepted={})", sessionId, accepted)
        channel.send(ChannelMessage.Text(messageSource.getMessage(ackKey, null, locale)))
        state[sessionId] = current.copy(phase = Phase.DONE, pendingContextProposal = null)
        return Phase.DONE
    }

    private fun buildContextProposalChoice(
        suggestion: String,
        locale: Locale,
        formatter: MessageFormatter,
    ): ChannelMessage.Choice {
        val prompt = messageSource.getMessage(
            "planning.context_proposal.question", arrayOf(formatter.italic(suggestion)), locale,
        )
        return ChannelMessage.Choice(
            prompt = prompt,
            options = listOf(
                ChoiceOption(CONTEXT_PROPOSAL_ACCEPT, messageSource.getMessage("planning.context_proposal.accept", null, locale)),
                ChoiceOption(CONTEXT_PROPOSAL_DECLINE, messageSource.getMessage("planning.context_proposal.decline", null, locale)),
            ),
        )
    }

    /**
     * Re-renders the context-proposal question when the session is awaiting its answer, so a reloaded
     * web client can continue (like [capacityChoice] / [pendingReconcileChoice], this question isn't
     * part of the AI transcript). Returns null in any other phase.
     */
    fun pendingContextProposalChoice(sessionId: UUID, formatter: MessageFormatter): ChannelMessage.Choice? {
        val current = state[sessionId] ?: return null
        if (current.phase != Phase.AWAITING_CONTEXT_PROPOSAL_REPLY) return null
        val suggestion = current.pendingContextProposal ?: return null
        val locale = userSettingsService.getLocale(current.userId)
        return buildContextProposalChoice(suggestion, locale, formatter)
    }

    // ── Helpers --------------------------------------------------------------------------

    private fun buildCapacityPrompt(weekStart: LocalDate, locale: Locale, formatter: MessageFormatter): String {
        val weekEnd = weekStart.plusDays(6)
        val fmt = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
        val period = "${weekStart.format(fmt)} – ${weekEnd.format(fmt)}"
        val question = messageSource.getMessage("planning.capacity.question", null, locale)
        return "${formatter.bold(period)}\n$question"
    }

    private fun buildCapacityOptions(locale: Locale) = listOf(
        ChoiceOption("light", messageSource.getMessage("planning.capacity.option.light", null, locale)),
        ChoiceOption("normal", messageSource.getMessage("planning.capacity.option.normal", null, locale)),
        ChoiceOption("heavy", messageSource.getMessage("planning.capacity.option.heavy", null, locale)),
        ChoiceOption("skip", messageSource.getMessage("planning.capacity.option.skip", null, locale)),
    )

    private fun finalizeSubmission(sessionId: UUID, plan: AgreedPlan) {
        val current = state[sessionId] ?: return
        val session = planningSessionService.findById(current.userId, sessionId)
        val revising = session?.status == PlanningSessionStatus.COMPLETED
        log.debug(
            "Finalizing submission for session {} (revising={}, tasks={})",
            sessionId, revising, plan.tasks.size,
        )
        val finalPlan = if (revising) withWithheldTasks(sessionId, current, plan) else plan
        if (revising) {
            planFinalizationService.revisePlan(current.userId, sessionId, finalPlan)
        } else {
            planFinalizationService.complete(current.userId, sessionId, finalPlan)
        }
        state[sessionId] = current.copy(phase = Phase.DONE, agreedPlan = finalPlan)
    }

    /**
     * A revision replaces the whole plan, so tasks the model wasn't shown go back in as they are now.
     * Without them, their invitations would be cancelled.
     */
    private fun withWithheldTasks(sessionId: UUID, current: OrchestratorState, plan: AgreedPlan): AgreedPlan {
        if (current.withheldTaskIds.isEmpty()) return plan
        val listed = plan.tasks.map { it.taskId }.toSet()
        val kept = plannedTaskService.findForSession(current.userId, sessionId)
            .filter { it.taskId in current.withheldTaskIds && it.taskId !in listed }
        log.debug("Session {}: keeping {} planned task(s) the assistant wasn't shown", sessionId, kept.size)
        return plan.copy(tasks = plan.tasks + kept)
    }

    private fun resolveZone(userId: UUID): java.time.ZoneId =
        runCatching { java.time.ZoneId.of(userSettingsService.getOrCreate(userId).timeZone) }
            .getOrDefault(java.time.ZoneId.of("UTC"))

    private fun markConversing(sessionId: UUID) {
        val current = state[sessionId] ?: return
        if (current.phase != Phase.DONE && current.phase != Phase.AWAITING_INTERACTIVE_REPLY) {
            state[sessionId] = current.copy(phase = Phase.CONVERSING)
        }
    }

    private fun inboundAsText(inbound: ChannelInbound): String = when (inbound) {
        is ChannelInbound.Text -> inbound.text
        is ChannelInbound.Selection -> inbound.freeText ?: inbound.optionId
        is ChannelInbound.Media -> inbound.caption.orEmpty()
    }

    enum class Phase {
        AWAITING_CAPACITY,
        AWAITING_HELPER_REPLY,
        AWAITING_RECONCILE_REPLY,
        CONVERSING,
        AWAITING_INTERACTIVE_REPLY,
        AWAITING_CONTEXT_PROPOSAL_REPLY,
        DONE,
    }

    data class OrchestratorState(
        val phase: Phase,
        val userId: UUID,
        val conversationId: UUID?,
        val capacityHint: String?,
        val weekStart: LocalDate? = null,
        val agreedPlan: AgreedPlan? = null,
        val pendingInteractive: List<PendingInteractive> = emptyList(),
        /** The stuck-task helper's question on screen, while in [Phase.AWAITING_HELPER_REPLY]. */
        val pendingHelper: HelperState? = null,
        /** How the helper ended, when the planner has to pick it up (a breakdown, motivation). */
        val helperOutcome: HelperOutcome.NeedsPlanner? = null,
        /** Reconciliation questions still awaiting an answer, in order (head = currently shown). */
        val pendingReconcile: List<ReconcileItem> = emptyList(),
        /** Tasks the user chose to carry over during reconciliation, fed to the assistant's context. */
        val carriedOver: List<UnfinishedPlannedTask> = emptyList(),
        /** Tasks in the plan being revised that the model wasn't shown, because AI may not read their board. */
        val withheldTaskIds: Set<UUID> = emptySet(),
        /** The context-block addition the assistant proposed at finalize, awaiting the user's accept/reject. */
        val pendingContextProposal: String? = null,
    )

    /** A single pre-session reconciliation question plus the task and options it binds to. */
    data class ReconcileItem(
        val taskId: UUID,
        val title: String,
        val message: ChannelMessage.Choice,
        val options: List<ChoiceOption>,
    )

    data class PendingInteractive(
        val toolCallId: String,
        val toolName: String,
        val message: ChannelMessage.Choice,
        val options: List<ChoiceOption>,
    )

    private data class SayArgs(
        val text: String,
        @JsonProperty("suggested_replies") val suggestedReplies: List<String>? = null,
    )

    private data class AskChoiceArgs(
        val prompt: String,
        val options: List<ChoiceOptionArg>,
    )

    private data class ChoiceOptionArg(
        val id: String,
        val label: String,
    )

    companion object {
        const val CONVERSATION_TYPE = "weekly_planning"
        const val SAY_TOOL_NAME = "say"
        const val ESCAPE_OPTION_ID = "discuss"

        // Written for the model to read: it names the expected shape so the retry can fix it.
        private const val INVALID_ASK_CHOICE_RESULT =
            """{"error":"invalid arguments; nothing was shown to the user. Expected """ +
                """{\"prompt\": string, \"options\": [{\"id\": string, \"label\": string}, ...]}, """ +
                """each option an object. Call ask_choice again with corrected arguments."}"""

        // Context-proposal accept/reject option ids (bound in handleContextProposalReply).
        const val CONTEXT_PROPOSAL_ACCEPT = "remember"
        const val CONTEXT_PROPOSAL_DECLINE = "skip"

        // Reconciliation-choice option ids (stable; bound in handleReconcileReply / applyReconcileAction).
        const val RECONCILE_DONE = "done"
        const val RECONCILE_CARRY = "carry"
        const val RECONCILE_QUEUE = "queue"
        const val RECONCILE_ARCHIVE = "archive"

        // Canonical English labels used as capacity context for the LLM (language-independent).
        private val CAPACITY_EN_LABELS = mapOf(
            "light" to "Light week",
            "normal" to "Normal week",
            "heavy" to "Heavy week — keep it minimal",
        )
    }
}
