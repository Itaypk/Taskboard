package dev.itayp.tasker.planning

import dev.itayp.tasker.ai.access.AiAccessService
import dev.itayp.tasker.ai.prompt.ExternalContent
import dev.itayp.tasker.ai.prompt.PromptTemplateLoader
import dev.itayp.tasker.channel.MessageFormatter
import dev.itayp.tasker.model.BacklogTask
import dev.itayp.tasker.model.BacklogTaskCategory
import dev.itayp.tasker.model.BacklogTaskTag
import dev.itayp.tasker.model.BoardSummary
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.notification.NotificationChannelSummary
import dev.itayp.tasker.planning.dto.AgreedPlanTask
import dev.itayp.tasker.planning.dto.AgreedTimeSlot
import dev.itayp.tasker.service.BacklogTaskCategoryService
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.BacklogTaskTagService
import dev.itayp.tasker.service.BoardService
import dev.itayp.tasker.service.UserSettingsService
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Assembles the weekly planning system prompt. Order mirrors `docs/MEMORY-MODEL.md`:
 * stable user context → previous week's plan and notes → diff → backlog candidates → calendar →
 * capacity → environment.
 */
@Service
class WeeklyPlanningPromptAssembler(
    private val templateLoader: PromptTemplateLoader,
    private val userSettingsService: UserSettingsService,
    private val plannerTaskSelector: PlannerTaskSelector,
    private val planningSessionService: PlanningSessionService,
    private val plannedTaskService: PlannedTaskService,
    private val backlogTaskService: BacklogTaskService,
    private val calendarWindowProvider: CalendarWindowProvider,
    private val categoryService: BacklogTaskCategoryService,
    private val tagService: BacklogTaskTagService,
    private val boardService: BoardService,
    private val aiAccessService: AiAccessService,
    private val notificationChannelSummary: NotificationChannelSummary,
    private val clock: Clock,
) {

    fun assembleSystemPrompt(
        userId: UUID,
        capacityHint: String,
        weekStart: LocalDate,
        formatter: MessageFormatter,
        carriedOver: List<UnfinishedPlannedTask> = emptyList(),
        helperOutcome: HelperOutcome.NeedsPlanner? = null,
    ): String {
        val settings = userSettingsService.getOrCreate(userId)
        val displayName = settings.displayName?.takeIf { it.isNotBlank() } ?: "there"
        val zone = runCatching { ZoneId.of(settings.timeZone) }.getOrDefault(ZoneId.of("UTC"))

        val today = LocalDate.ofInstant(clock.instant(), zone)
        val selection = plannerTaskSelector.select(userId, today, weekStart, zone)
        // Drop boards a co-member has opted out of: the LLM mustn't see their categories/tags or
        // be allowed to target them via create_task. PlannerTaskSelector applies the same filter.
        val allowedBoardIds = aiAccessService.aiAllowedBoardIds(userId)
        val boards = boardService.listBoardsForUser(userId).filter { it.id in allowedBoardIds }
        val previousPlan = planningSessionService.findPreviousPlan(userId, weekStart)
        val diff = planningSessionService.diffSincePreviousSession(userId, weekStart)

        val weekEnd = weekStart.plusDays(7)
        val calendarFrom = weekStart.atStartOfDay(zone).toInstant()
        val calendarTo = weekEnd.atStartOfDay(zone).toInstant()
        val calendar = calendarWindowProvider.describeWindow(userId, calendarFrom, calendarTo)

        return templateLoader.load("weekly-planning/system.md").render(mapOf(
            "display_name" to displayName,
            "staying_on_task" to renderStayingOnTask(),
            "external_content_rule" to ExternalContent.RULE,
            "user_context_block" to (settings.contextBlock?.takeIf { it.isNotBlank() }
                ?: "No personal context shared yet."),
            "previous_plan" to renderPreviousPlan(userId, previousPlan, allowedBoardIds, zone),
            "task_change_summary" to renderDiff(userId, today, diff),
            "carried_over_tasks" to renderCarriedOver(carriedOver),
            // Null leaves the whole section out: the guidance is only worth its tokens when it applies.
            "task_helper" to helperOutcome?.let { renderTaskHelper(it) },
            "urgent_tasks" to renderTaskList(selection.urgent, selection.alreadyPlanned, selection.alreadyScheduled, selection.boardNames),
            "stale_tasks" to renderTaskList(selection.stale, selection.alreadyPlanned, selection.alreadyScheduled, selection.boardNames),
            "categories" to renderCategoriesForBoards(userId, boards),
            "tags" to renderTagsForBoards(userId, boards),
            "calendar_window" to calendar,
            "delivery_methods" to notificationChannelSummary.describe(userId),
            "capacity_hint" to capacityHint.ifBlank { "Not stated." },
            "today_iso" to today.format(DateTimeFormatter.ISO_LOCAL_DATE),
            "week_start_iso" to weekStart.format(DateTimeFormatter.ISO_LOCAL_DATE),
            "week_end_iso" to weekStart.plusDays(6).format(DateTimeFormatter.ISO_LOCAL_DATE),
            "user_timezone" to zone.id,
            "preferred_language" to (UserSettingsService.SUPPORTED_LANGUAGES.firstOrNull { settings.preferredLanguage == it.code }?.label ?: settings.preferredLanguage),
            "user_gender" to genderInstruction(settings.gender),
            "assistant_name" to ASSISTANT_NAME,
            "assistant_gender" to ASSISTANT_GENDER,
            "formatting_guidance" to formatter.promptGuidance(),
        ))
    }

    fun renderKickoff(
        capacityHint: String,
        carriedOver: List<UnfinishedPlannedTask> = emptyList(),
        helperOutcome: HelperOutcome.NeedsPlanner? = null,
    ): String =
        templateLoader.load("weekly-planning/kickoff-message.md").render(mapOf(
            "capacity_hint" to capacityHint.ifBlank { "Not stated." },
            "carried_over_note" to renderCarriedOverNote(carriedOver),
            "task_helper_note" to (helperOutcome?.let { renderTaskHelperNote(it) } ?: ""),
        ))

    /**
     * Builds the system prompt for a revise session. Unlike [assembleSystemPrompt], this drops
     * the capacity hint and the urgent/stale candidate lists — the conversation is about
     * editing an existing plan, not proposing one from scratch.
     *
     * [withheldSlots] are the times of planned tasks the model may not see (AI is off on their board).
     * It gets the times alone, so it doesn't schedule over them.
     */
    fun assembleRevisionSystemPrompt(
        userId: UUID,
        session: PlanningSession,
        currentPlanTasks: List<AgreedPlanTask>,
        withheldSlots: List<AgreedTimeSlot>,
        formatter: MessageFormatter,
    ): String {
        val settings = userSettingsService.getOrCreate(userId)
        val displayName = settings.displayName?.takeIf { it.isNotBlank() } ?: "there"
        val zone = runCatching { ZoneId.of(settings.timeZone) }.getOrDefault(ZoneId.of("UTC"))

        val today = LocalDate.ofInstant(clock.instant(), zone)
        val weekStart = session.weekStart
        val diff = planningSessionService.diffSincePreviousSession(userId, weekStart)

        val weekEnd = weekStart.plusDays(7)
        val calendarFrom = weekStart.atStartOfDay(zone).toInstant()
        val calendarTo = weekEnd.atStartOfDay(zone).toInstant()
        val calendar = calendarWindowProvider.describeWindow(userId, calendarFrom, calendarTo)

        val plannedAt = session.endedAt ?: session.startedAt
        val daysSinceCompleted = Duration.between(plannedAt, clock.instant()).toDays()
        // Drop boards a co-member has opted out of: the LLM mustn't see their categories/tags or
        // be allowed to target them via create_task. PlannerTaskSelector applies the same filter.
        val allowedBoardIds = aiAccessService.aiAllowedBoardIds(userId)
        val boards = boardService.listBoardsForUser(userId).filter { it.id in allowedBoardIds }

        return templateLoader.load("weekly-planning/revise-system.md").render(mapOf(
            "display_name" to displayName,
            "staying_on_task" to renderStayingOnTask(),
            "external_content_rule" to ExternalContent.RULE,
            "user_context_block" to (settings.contextBlock?.takeIf { it.isNotBlank() }
                ?: "No personal context shared yet."),
            "plan_notes" to renderNotes(session, zone),
            "current_plan" to renderCurrentPlan(currentPlanTasks),
            "withheld_slots" to renderWithheldSlots(withheldSlots),
            "categories" to renderCategoriesForBoards(userId, boards),
            "tags" to renderTagsForBoards(userId, boards),
            "plan_finalized_at" to plannedAt.toString(),
            "days_since_finalized" to daysSinceCompleted.toString(),
            "task_change_summary" to renderDiff(userId, today, diff),
            "calendar_window" to calendar,
            "delivery_methods" to notificationChannelSummary.describe(userId),
            "today_iso" to today.format(DateTimeFormatter.ISO_LOCAL_DATE),
            "week_start_iso" to weekStart.format(DateTimeFormatter.ISO_LOCAL_DATE),
            "week_end_iso" to weekStart.plusDays(6).format(DateTimeFormatter.ISO_LOCAL_DATE),
            "user_timezone" to zone.id,
            "preferred_language" to (UserSettingsService.SUPPORTED_LANGUAGES.firstOrNull { settings.preferredLanguage == it.code }?.label ?: settings.preferredLanguage),
            "user_gender" to genderInstruction(settings.gender),
            "assistant_name" to ASSISTANT_NAME,
            "assistant_gender" to ASSISTANT_GENDER,
            "formatting_guidance" to formatter.promptGuidance(),
        ))
    }

    fun renderReviseKickoff(): String =
        templateLoader.load("weekly-planning/revise-kickoff-message.md").render(emptyMap())

    private fun renderCurrentPlan(tasks: List<AgreedPlanTask>): String {
        if (tasks.isEmpty()) return "_(the plan has no scheduled tasks)_"
        return ExternalContent.wrap("tasks", tasks.joinToString("\n") { task ->
            buildString {
                append("- [").append(task.taskId).append("] ")
                append(task.title)
                if (task.slots.isNotEmpty()) {
                    append("\n    slots:")
                    task.slots.forEach { slot ->
                        append("\n      • ").append(slot.startIso).append(" → ").append(slot.endIso)
                        slot.label?.takeIf { it.isNotBlank() }?.let { append(" (").append(it).append(")") }
                    }
                }
                task.notes?.takeIf { it.isNotBlank() }?.let {
                    append("\n    notes: ").append(it.lineSequence().joinToString(" ").trim())
                }
            }
        })
    }

    private fun renderWithheldSlots(slots: List<AgreedTimeSlot>): String {
        if (slots.isEmpty()) return ""
        return "\nAlso scheduled, on boards you can't see. These stay as they are: work around the times, never " +
            "list them in `submit_plan`, and tell the user they can only be changed on the board if asked:\n" +
            slots.joinToString("\n") { "- ${it.startIso} → ${it.endIso}" } + "\n"
    }

    /**
     * Last week's plan, from the data rather than model-written prose: each task with whether it got
     * done and when it was scheduled, then the notes written about that week. Tasks since deleted, or
     * on a board a co-member opted out of AI for, are left out (the diff already reports deletions).
     */
    private fun renderPreviousPlan(userId: UUID, previous: PlanningSession?, allowedBoardIds: Set<UUID>, zone: ZoneId): String {
        if (previous == null) return "No previous plan on record."
        val planned = plannedTaskService.findForSession(userId, previous.id)
        val live = backlogTaskService.findTasksAcrossBoards(userId, planned.map { it.taskId })
            .filter { it.boardId in allowedBoardIds }
            .associateBy { it.id }
        val lines = planned.mapNotNull { task ->
            val backlogTask = live[task.taskId] ?: return@mapNotNull null
            buildString {
                append("- ").append(backlogTask.title)
                append(" · ").append(
                    when (backlogTask.status) {
                        TaskStatus.DONE -> "done"
                        TaskStatus.ARCHIVED -> "archived"
                        TaskStatus.TODO -> "not done"
                    },
                )
                if (task.slots.isNotEmpty()) {
                    append(" · scheduled ").append(task.slots.joinToString(", ") { "${it.startIso} → ${it.endIso}" })
                }
            }
        }
        val tasks = if (lines.isEmpty()) "_(no tasks scheduled)_" else ExternalContent.wrap("tasks", lines.joinToString("\n"))
        val weekEnd = previous.weekStart.plusDays(6)
        return "Week of ${previous.weekStart} – $weekEnd\n\n$tasks\n\n${renderNotes(previous, zone)}"
    }

    /** The week note, then the revision notes oldest first, for either prompt. */
    private fun renderNotes(session: PlanningSession, zone: ZoneId): String = buildString {
        append("Week note: ").append(session.weekNote ?: "_(none)_")
        if (session.revisionNotes.isNotEmpty()) {
            append("\nRevision notes:")
            session.revisionNotes.forEach { note ->
                append("\n- ").append(note.at.atZone(zone).toLocalDate()).append(": ").append(note.text)
            }
        }
    }

    /** Shared scope/off-topic guidance, kept in one file so both prompts stay in sync. */
    private fun renderStayingOnTask(): String =
        templateLoader.load("weekly-planning/staying-on-task.md").render(emptyMap())

    private fun renderCategoryLines(categories: List<BacklogTaskCategory>): String {
        if (categories.isEmpty()) return "_(none)_"
        return categories.joinToString("\n") { "- [${it.id}] ${it.label}" }
    }

    private fun renderTagLines(tags: List<BacklogTaskTag>): String {
        if (tags.isEmpty()) return "_(none yet)_"
        return tags.joinToString("\n") { "- [${it.id}] ${it.label} (${it.colorId.name.lowercase()})" }
    }

    /**
     * Categories for `create_task`. When the default board is the only one, a flat list.
     * Otherwise the list is grouped under a board header carrying the `board_id` so the model can
     * target a board via `create_task(board_id=…)`; the default board (used when `board_id` is
     * omitted) is marked. It is missing from [boards] when it is closed to AI, and then every task
     * needs a `board_id`.
     */
    private fun renderCategoriesForBoards(userId: UUID, boards: List<BoardSummary>): String {
        if (boards.isEmpty()) return "_(none)_"
        boards.singleOrNull()?.takeIf { it.isDefault }?.let {
            return renderCategoryLines(categoryService.getCategories(userId, it.id))
        }
        return boards.joinToString("\n\n") { board ->
            val header = "Board \"${board.name}\" (board_id: ${board.id})${if (board.isDefault) " — default" else ""}"
            "$header\n" + renderCategoryLines(categoryService.getCategories(userId, board.id))
        }
    }

    private fun renderTagsForBoards(userId: UUID, boards: List<BoardSummary>): String {
        if (boards.size <= 1) {
            val boardId = boards.firstOrNull()?.id ?: return "_(none yet)_"
            return renderTagLines(tagService.getTags(userId, boardId))
        }
        return boards.joinToString("\n\n") { board ->
            "Board \"${board.name}\" (board_id: ${board.id})\n" + renderTagLines(tagService.getTags(userId, board.id))
        }
    }

    private fun genderInstruction(gender: String?): String = when (gender) {
        "masculine" -> "masculine grammatical gender (he/him forms)"
        "feminine" -> "feminine grammatical gender (she/her forms)"
        else -> "gender-neutral language (they/them forms or avoid gendering)"
    }

    private fun renderTaskList(
        tasks: List<BacklogTask>,
        alreadyPlanned: Map<UUID, LocalDate>,
        alreadyScheduled: Map<UUID, LocalDate>,
        boardNames: Map<UUID, String>,
    ): String {
        if (tasks.isEmpty()) return "_(none)_"
        // Only label boards when the user has more than one — a single-board user sees no change.
        val showBoard = boardNames.size > 1
        return ExternalContent.wrap("tasks", tasks.joinToString("\n") { task ->
            buildString {
                append("- [").append(task.id).append("] ").append(task.title)
                if (showBoard) boardNames[task.boardId]?.let { append(" · board=").append(it) }
                task.priority?.let { append(" · priority=").append(it.name.lowercase()) }
                task.deadline?.let { append(" · deadline=").append(it) }
                task.estimatedMinutes?.let { append(" · est=").append(it).append("m") }
                task.relevantFrom?.let { append(" · relevant_from=").append(it) }
                if (task.rescheduleCount > 0) append(" · rescheduled=").append(task.rescheduleCount)
                if (task.declineCount > 0) append(" · declined=").append(task.declineCount)
                alreadyPlanned[task.id]?.let { append(" · already_planned=").append(it) }
                alreadyScheduled[task.id]?.let { append(" · already_scheduled=").append(it) }
                if (task.tags.isNotEmpty()) {
                    append(" · tags=")
                    append(task.tags.joinToString(",") { it.label })
                }
                task.description?.takeIf { it.isNotBlank() }?.let {
                    append("\n    ").append(it.lineSequence().joinToString(" ").trim())
                }
            }
        })
    }

    /**
     * The carry-over section for the system prompt: tasks the user, in the reconciliation sweep,
     * explicitly asked to pull into this week. Rendered like the candidate lists (`[id] title`) so the
     * model has a real `task_id` to schedule and submit.
     */
    private fun renderCarriedOver(tasks: List<UnfinishedPlannedTask>): String {
        if (tasks.isEmpty()) return "_(none)_"
        return ExternalContent.wrap("tasks", tasks.joinToString("\n") { "- [${it.taskId}] ${it.title}" })
    }

    /**
     * The stuck-task helper's hand-off (#232): the task, what the user said is in the way, and the
     * canned guidance for working through it. The guidance lives in its own template so a dedicated
     * helper conversation can reuse it later.
     */
    private fun renderTaskHelper(outcome: HelperOutcome.NeedsPlanner): String {
        val task = outcome.task
        val taskBlock = ExternalContent.wrap("task", buildString {
            append("- [").append(task.taskId).append("] ").append(task.title)
            task.description?.takeIf { it.isNotBlank() }?.let { append("\n    ").append(it.trim().replace("\n", "\n    ")) }
        })
        val signal = when (task.signal) {
            StuckSignal.SLIPPED -> "it was planned and slipped ${task.count} weeks running"
            StuckSignal.DECLINED -> "you proposed it in ${task.count} sessions and the user passed each time"
        }
        return templateLoader.load("weekly-planning/task-helper.md").render(mapOf(
            "signal" to signal,
            "diagnosis" to diagnosisFor(outcome),
            "task" to taskBlock,
            "guidance" to templateLoader.load("weekly-planning/task-helper-guidance.md").render(emptyMap()),
        ))
    }

    private fun renderTaskHelperNote(outcome: HelperOutcome.NeedsPlanner): String =
        " Before we pick the week, I'd like help with a task I keep not getting to:\n" +
            ExternalContent.wrap("task", "- ${outcome.task.title}") +
            "\nWhat's in the way: " + diagnosisFor(outcome)

    private fun diagnosisFor(outcome: HelperOutcome.NeedsPlanner): String = when (outcome) {
        is HelperOutcome.TooBig -> "it's too big or unclear."
        is HelperOutcome.Dreading -> "I keep dreading it."
        is HelperOutcome.InOwnWords -> "in my own words: \"${outcome.words}\""
    }

    /** A short kickoff note naming the carried-over tasks by title (ids stay out of the user-facing turn). */
    private fun renderCarriedOverNote(tasks: List<UnfinishedPlannedTask>): String {
        if (tasks.isEmpty()) return ""
        val titles = tasks.joinToString("\n") { "- ${it.title}" }
        return " The user chose to carry these unfinished tasks into this week:\n" + ExternalContent.wrap("tasks", titles)
    }

    /**
     * Renders the inter-session change feed. The past-tense buckets (completed/removed/deleted) are
     * reported verbatim — they're statements about history, and their title snapshots intentionally
     * survive the task row. The forward-looking ones ("newly added", "reopened") name tasks the model
     * is invited to propose, so they're intersected with what the planner can actually schedule today;
     * otherwise it offers work that isn't in the backlog (see [PlannerTaskSelector.visibleTaskIds]).
     */
    private fun renderDiff(userId: UUID, today: LocalDate, diff: TaskChangeSummary): String {
        if (diff.totalEvents == 0) return NO_CHANGES_NOTE
        val actionable = plannerTaskSelector.visibleTaskIds(
            userId, today, (diff.createdDuringWindow + diff.reopened).map { it.taskId }.distinct(),
        )
        val lines = mutableListOf<String>()
        if (diff.completed.isNotEmpty()) {
            lines += "Completed: " + diff.completed.joinToString(", ") { it.title }
        }
        val newlyAdded = diff.createdDuringWindow.filter { it.taskId in actionable }
        if (newlyAdded.isNotEmpty()) {
            lines += "Newly added: " + newlyAdded.joinToString(", ") { it.title }
        }
        val reopened = diff.reopened.filter { it.taskId in actionable }
        if (reopened.isNotEmpty()) {
            lines += "Reopened: " + reopened.joinToString(", ") { it.title }
        }
        if (diff.removed.isNotEmpty()) {
            lines += "Removed from the backlog: " + diff.removed.joinToString(", ") { it.title }
        }
        if (diff.deleted.isNotEmpty()) {
            lines += "Deleted: " + diff.deleted.joinToString(", ") { it.title }
        }
        // Everything that happened was filtered out — say so plainly rather than emitting a blank block.
        return if (lines.isEmpty()) NO_CHANGES_NOTE else ExternalContent.wrap("task changes", lines.joinToString("\n"))
    }

    companion object {
        const val ASSISTANT_NAME = "Backlog"
        private const val NO_CHANGES_NOTE = "No backlog changes recorded since the last session."
        const val ASSISTANT_GENDER = "neutral"
    }
}
