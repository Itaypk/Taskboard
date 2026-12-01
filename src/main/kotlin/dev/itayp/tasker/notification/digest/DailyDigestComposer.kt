package dev.itayp.tasker.notification.digest

import dev.itayp.tasker.model.BacklogTask
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.planning.PlannedTaskService
import dev.itayp.tasker.planning.PlanningSessionService
import dev.itayp.tasker.planning.dto.AgreedPlanTask
import dev.itayp.tasker.service.BacklogTaskService
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID

/** What a daily digest says, before rendering. Titles are decrypted and must never be logged. */
data class DailyDigestContent(
    /** Today's planned blocks, by start time. */
    val today: List<PlannedBlock>,
    /** Due tasks outside the plan, already capped; these are the ones the mute buttons act on. */
    val due: List<DueTask>,
    /** How many more due tasks there were beyond [due]. */
    val dueOverflow: Int,
    /** What others changed on shared boards (#427), already capped; boards without lines are left out. */
    val boards: List<BoardChanges> = emptyList(),
    /** How many more board changes there were beyond [boards]. */
    val boardOverflow: Int = 0,
) {
    /** Edits alone don't make a digest worth sending; they only ride along with something else. */
    val isEmpty: Boolean get() = today.isEmpty() && due.isEmpty() && boards.none { board -> board.changes.any { it.isNews } }

    /** [boardId] backs the email digest's link to the task's board. */
    data class PlannedBlock(val title: String, val start: LocalTime, val boardId: UUID)

    data class DueTask(val taskId: UUID, val title: String, val deadline: LocalDate, val boardId: UUID)
}

/**
 * Computes the daily digest's two sections for a user (see docs/DAILY-DIGEST.md, "What's in the
 * digest, precisely"):
 *  - **today**: blocks in the current week's finalized plan that start today, for tasks still open;
 *  - **due**: open tasks outside that plan whose deadline is today or earlier, minus active mutes.
 */
@Component
class DailyDigestComposer(
    private val planningSessionService: PlanningSessionService,
    private val plannedTaskService: PlannedTaskService,
    private val backlogTaskService: BacklogTaskService,
    private val muteService: DeadlineReminderMuteService,
    private val boardChangesComposer: BoardChangesComposer,
) {

    /** [boardChangesSince] null leaves the shared-boards section out. */
    fun compose(
        userId: UUID,
        today: LocalDate,
        zone: ZoneId,
        includeDue: Boolean,
        boardChangesSince: Instant? = null,
        includeBoardEdits: Boolean = false,
    ): DailyDigestContent {
        val planned = planningSessionService.findCurrentPlan(userId)
            ?.let { plannedTaskService.findForSession(userId, it.id) }
            .orEmpty()

        val due = if (includeDue) dueTasks(userId, planned, today) else emptyList()
        val boards = boardChangesSince?.let { boardChangesComposer.compose(userId, it, includeBoardEdits) }.orEmpty()
        val boardChangeCount = boards.sumOf { it.changes.size }
        return DailyDigestContent(
            today = todayBlocks(userId, planned, today, zone),
            due = due.take(MAX_DUE_TASKS),
            dueOverflow = (due.size - MAX_DUE_TASKS).coerceAtLeast(0),
            boards = capBoardChanges(boards),
            boardOverflow = (boardChangeCount - MAX_BOARD_CHANGES).coerceAtLeast(0),
        )
    }

    /**
     * Keeps [MAX_BOARD_CHANGES] lines across all boards, news before edits, so a busy board's edits
     * can't push another board's news out. Boards and lines keep their order.
     */
    private fun capBoardChanges(boards: List<BoardChanges>): List<BoardChanges> {
        // By identity: two lines can be equal (same title, kind and actor on two boards).
        val kept = Collections.newSetFromMap(IdentityHashMap<BoardChange, Boolean>())
        boards.flatMap { it.changes }.sortedBy { !it.isNews }.take(MAX_BOARD_CHANGES).forEach { kept += it }
        return boards.mapNotNull { board ->
            board.changes.filter { it in kept }.takeIf { it.isNotEmpty() }?.let { board.copy(changes = it) }
        }
    }

    private fun todayBlocks(
        userId: UUID,
        planned: List<AgreedPlanTask>,
        today: LocalDate,
        zone: ZoneId,
    ): List<DailyDigestContent.PlannedBlock> {
        val startsToday = planned.flatMap { task ->
            task.slots.mapNotNull { slot ->
                val start = runCatching { OffsetDateTime.parse(slot.startIso).atZoneSameInstant(zone) }.getOrNull()
                if (start?.toLocalDate() == today) task.taskId to start else null
            }
        }
        if (startsToday.isEmpty()) return emptyList()

        // Live backlog state, not the planning snapshot: drop what's since been done, archived or
        // deleted, and pick up renames.
        val openTasks = backlogTaskService
            .findTasksAcrossBoards(userId, startsToday.map { it.first }.toSet())
            .filter { it.status == TaskStatus.TODO }
            .associateBy { it.id }
        return startsToday
            .mapNotNull { (taskId, start) -> openTasks[taskId]?.let { start to it } }
            .sortedBy { (start, _) -> start }
            .map { (start, task) -> DailyDigestContent.PlannedBlock(task.title, start.toLocalTime(), task.boardId) }
    }

    private fun dueTasks(userId: UUID, planned: List<AgreedPlanTask>, today: LocalDate): List<DailyDigestContent.DueTask> {
        val plannedIds = planned.map { it.taskId }.toSet()
        val mutes = muteService.findMutes(userId)
        return backlogTaskService.findDueTasksAcrossBoards(userId, today)
            .filter { task ->
                val deadline = task.deadline ?: return@filter false
                task.id !in plannedIds &&
                    !task.tutorial &&
                    // A task assigned to another member is theirs to worry about.
                    (task.assigneeUserId == null || task.assigneeUserId == userId) &&
                    mutes[task.id]?.silences(deadline, today) != true
            }
            .sortedWith(DUE_ORDER)
            .map { DailyDigestContent.DueTask(it.id, it.title, it.deadline!!, it.boardId) }
    }

    companion object {
        const val MAX_DUE_TASKS = 10
        const val MAX_BOARD_CHANGES = 10

        /** Oldest deadline first, then highest priority (unset priority last). */
        private val DUE_ORDER: Comparator<BacklogTask> =
            compareBy<BacklogTask> { it.deadline }.thenByDescending { it.priority?.ordinal ?: -1 }
    }
}
