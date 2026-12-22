package dev.itayp.tasker.external

import dev.itayp.tasker.ai.access.ReadableBoards
import dev.itayp.tasker.oneoff.CancelOutcome
import dev.itayp.tasker.oneoff.OneOffEvent
import dev.itayp.tasker.oneoff.OneOffEventService
import dev.itayp.tasker.planning.DirectPlanResult
import dev.itayp.tasker.planning.DirectPlanService
import dev.itayp.tasker.planning.DirectPlanSlot
import dev.itayp.tasker.planning.DirectPlanTask
import dev.itayp.tasker.planning.InviteDeliveryResolver
import dev.itayp.tasker.planning.PlannedTaskService
import dev.itayp.tasker.planning.PlanningSession
import dev.itayp.tasker.planning.PlanningSessionService
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.BoardService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * Weekly plans for a caller that does its own planning (issue #377): read a week, replace its plan,
 * cancel a one-off event. There is no conversation here, and no draft: the caller submits the
 * finished plan and Backlog provides the display, calendar delivery and board sharing.
 *
 * Shared by the REST controller and any other external surface. Writes go through
 * [DirectPlanService], which reaches the same finalization path as the built-in planner; reads
 * compose the existing membership-scoped services. Callers must hold the `plan` scope (enforced by
 * each surface), because a plan change sends calendar invitations. Refusals are thrown as
 * [ExternalApiProblem]. `readable` is which boards the surface may show its caller, as in
 * [ExternalTaskOperations]: planned tasks on the others are counted but not shown, and a submit
 * leaves them as they are.
 */
@Component
class ExternalPlanOperations(
    private val directPlanService: DirectPlanService,
    private val planningSessionService: PlanningSessionService,
    private val plannedTaskService: PlannedTaskService,
    private val backlogTaskService: BacklogTaskService,
    private val boardService: BoardService,
    private val oneOffEventService: OneOffEventService,
    private val inviteDeliveryResolver: InviteDeliveryResolver,
) {

    /** The outcome of [submitPlan]: the week as it now stands, and whether this was its first plan. */
    data class SubmittedPlan(val week: ExternalWeekPlanResponse, val created: Boolean)

    /**
     * A week's plan and events, `plan: null` for a week that was never planned. [week] is
     * `current`, `next`, or the week's first day as `YYYY-MM-DD`.
     */
    fun getWeek(userId: UUID, week: String, includeHidden: Boolean, readable: ReadableBoards): ExternalWeekPlanResponse {
        val weekStart = resolveWeek(userId, week)
        directPlanService.weekStartProblem(userId, weekStart)?.let { badRequest(it) }
        val session = planningSessionService.findPlanForWeek(userId, weekStart)
        return weekResponse(userId, weekStart, session, includeHidden, readable)
    }

    /** Replaces the week's plan with the submitted one. */
    fun submitPlan(
        userId: UUID,
        week: String,
        includeHidden: Boolean,
        request: ExternalSubmitPlanRequest,
        readable: ReadableBoards,
    ): SubmittedPlan {
        val weekStart = resolveWeek(userId, week)
        val rawTasks = request.tasks
            ?: badRequest("'tasks' is required: the whole plan, as [{taskId, slots: [{start, end}]}]. An empty list clears the plan.")
        if ((request.note?.length ?: 0) > MAX_NOTE_LENGTH) badRequest("'note' is longer than $MAX_NOTE_LENGTH characters.")

        val tasks = rawTasks.mapIndexed { index, input -> parseTask(index, input) }

        return when (val result = directPlanService.submit(userId, weekStart, tasks, request.note, readable)) {
            is DirectPlanResult.Applied -> {
                logger.debug("External API submitted plan {} (created={})", result.session.id, result.created)
                SubmittedPlan(weekResponse(userId, weekStart, result.session, includeHidden, readable), result.created)
            }
            is DirectPlanResult.Rejected -> when (result.kind) {
                DirectPlanResult.Kind.INVALID -> badRequest(result.detail)
                DirectPlanResult.Kind.UNPROCESSABLE -> unprocessable(result.detail)
                DirectPlanResult.Kind.CONFLICT -> conflict(result.detail)
            }
        }
    }

    /**
     * Cancels a one-off event before it starts, sending a calendar cancellation. Cancelling an
     * already-cancelled event succeeds.
     */
    fun cancelEvent(userId: UUID, eventId: UUID) {
        when (oneOffEventService.cancelEvent(userId, eventId)) {
            is CancelOutcome.Cancelled, CancelOutcome.AlreadyCancelled ->
                logger.info("External API cancelled event {}", eventId)
            CancelOutcome.NotFound -> notFound("No event $eventId among your events.")
            CancelOutcome.AlreadyStarted ->
                conflict("Event $eventId has already started, so it can no longer be cancelled.")
        }
    }

    private fun weekResponse(
        userId: UUID,
        weekStart: LocalDate,
        session: PlanningSession?,
        includeHidden: Boolean,
        readable: ReadableBoards,
    ): ExternalWeekPlanResponse {
        val week = directPlanService.week(userId, weekStart)
        return ExternalWeekPlanResponse(
            weekStart = weekStart.toString(),
            weekEnd = weekStart.plusDays(6).toString(),
            timeZone = week.zone.id,
            calendarDelivery = calendarDelivery(userId),
            plan = session?.let { planResponse(userId, it, includeHidden, readable) },
            events = oneOffEventService.listForLocalWeek(userId, weekStart).map { it.toExternalResponse(week.zone) },
        )
    }

    private fun planResponse(
        userId: UUID,
        session: PlanningSession,
        includeHidden: Boolean,
        readable: ReadableBoards,
    ): ExternalPlanResponse {
        val planned = plannedTaskService.findForSession(userId, session.id)
        // Resolved by id, membership-scoped: a task on a board the user has since left drops out.
        val (shown, restricted) = backlogTaskService.findTasksAcrossBoards(userId, planned.map { it.taskId })
            .partition { it.boardId in readable }
        val tasks = shown.associateBy { it.id }
        val boardNames = boardService.listBoardsForUser(userId).associate { it.id to it.name }
        val visible = planned.filter { p -> tasks[p.taskId]?.let { includeHidden || !it.hiddenFromAssistant } == true }
        return ExternalPlanResponse(
            id = session.id.toString(),
            finalizedAt = session.endedAt?.toString(),
            weekNote = session.weekNote,
            revisionNotes = session.revisionNotes.map { ExternalRevisionNoteResponse(it.at.toString(), it.text) },
            tasks = visible.map { p ->
                val task = tasks.getValue(p.taskId)
                ExternalPlanTaskResponse(
                    task = task.toExternalResponse(boardNames[task.boardId] ?: ""),
                    slots = p.slots.map { ExternalSlotResponse(it.startIso, it.endIso, it.label) },
                    notes = p.notes,
                )
            },
            hiddenTasksOmitted = if (includeHidden) 0 else planned.count { p -> tasks[p.taskId]?.hiddenFromAssistant == true },
            restrictedTasksOmitted = restricted.size.takeIf { readable !== ReadableBoards.ALL },
        )
    }

    private fun calendarDelivery(userId: UUID): String = when {
        inviteDeliveryResolver.resolveEmailContext(userId) != null -> "email"
        inviteDeliveryResolver.deliversToFeed(userId) -> "feed"
        else -> "none"
    }

    private fun resolveWeek(userId: UUID, raw: String): LocalDate = when (raw.lowercase()) {
        "current" -> planningSessionService.currentWeekStart(userId)
        "next" -> planningSessionService.currentWeekStart(userId).plusDays(7)
        else -> runCatching { LocalDate.parse(raw) }.getOrNull()
            ?: badRequest("'$raw' is not a week. Use 'current', 'next', or the week's first day as YYYY-MM-DD.")
    }

    private fun parseTask(index: Int, input: ExternalPlanTaskInput): DirectPlanTask {
        val where = "tasks[$index]"
        val taskId = input.taskId?.toUuidOrNull() ?: fail("$where.taskId is missing or not a valid task id.")
        if ((input.notes?.length ?: 0) > MAX_TASK_NOTES_LENGTH) fail("$where.notes is longer than $MAX_TASK_NOTES_LENGTH characters.")
        val slots = input.slots.orEmpty().mapIndexed { slotIndex, slot ->
            val at = "$where.slots[$slotIndex]"
            if ((slot.label?.length ?: 0) > MAX_LABEL_LENGTH) fail("$at.label is longer than $MAX_LABEL_LENGTH characters.")
            DirectPlanSlot(
                start = parseTime(slot.start) ?: fail("$at.start $TIME_FORMAT"),
                end = parseTime(slot.end) ?: fail("$at.end $TIME_FORMAT"),
                label = slot.label,
            )
        }
        return DirectPlanTask(taskId = taskId, slots = slots, notes = input.notes)
    }

    private fun parseTime(raw: String?): OffsetDateTime? =
        raw?.let { try { OffsetDateTime.parse(it) } catch (_: DateTimeParseException) { null } }

    private fun fail(detail: String): Nothing = badRequest(detail)

    private fun OneOffEvent.toExternalResponse(zone: ZoneId) = ExternalEventResponse(
        id = id.toString(),
        title = title,
        start = startsAt.atZone(zone).toOffsetDateTime().toString(),
        end = endsAt.atZone(zone).toOffsetDateTime().toString(),
        location = location,
        notes = notes,
    )

    companion object {
        private val logger = LoggerFactory.getLogger(ExternalPlanOperations::class.java)
        private const val MAX_NOTE_LENGTH = 2000
        private const val MAX_TASK_NOTES_LENGTH = 1000
        private const val MAX_LABEL_LENGTH = 200
        private const val TIME_FORMAT =
            "is missing or not an ISO-8601 date-time with an offset, e.g. 2026-11-17T09:00:00+02:00."
    }
}
