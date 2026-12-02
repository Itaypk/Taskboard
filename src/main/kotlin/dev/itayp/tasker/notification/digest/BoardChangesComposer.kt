package dev.itayp.tasker.notification.digest

import dev.itayp.tasker.boardactivity.BoardActivityEntity
import dev.itayp.tasker.boardactivity.BoardActivityRepository
import dev.itayp.tasker.boardactivity.BoardActivityType
import dev.itayp.tasker.crypto.BoardCryptoService
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.planning.BacklogTaskChangeEventEntity
import dev.itayp.tasker.planning.BacklogTaskChangeEventRepository
import dev.itayp.tasker.planning.BacklogTaskChangeType
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.BoardService
import dev.itayp.tasker.service.MemberDisplayNameResolver
import dev.itayp.tasker.util.MarkdownChecklist
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/** One shared board's lines in the digest. */
data class BoardChanges(val boardId: UUID, val boardName: String, val changes: List<BoardChange>)

/**
 * One task's net change since the last digest, by someone other than the recipient. Titles are
 * decrypted and must never be logged. [actorName] is null when the actor's account is gone.
 */
data class BoardChange(
    val kind: Kind,
    val title: String,
    val actorName: String?,
    /** [Kind.REASSIGNED] only: who has the task now. */
    val assigneeName: String? = null,
    /** The SUBTASKS_* kinds only: how many items were ticked / added, net, and the checklist now. */
    val subtasks: Subtasks? = null,
) {
    /** In priority order: a task gets one line, for the first kind that applies. */
    enum class Kind {
        REMOVED, COMPLETED, ASSIGNED_YOU, UNASSIGNED_YOU, REASSIGNED, ADDED, REOPENED, SUBTASKS_DONE, SUBTASKS_ADDED, EDITED,
    }

    data class Subtasks(val count: Int, val done: Int, val total: Int)

    /** Anything but an edit is worth a digest on its own; edits only ride along. */
    val isNews: Boolean get() = kind != Kind.EDITED
}

/**
 * The digest's "On your shared boards" section (#427): what other members did on boards the user
 * shares, since [compose]'s `since`. Each task is reduced to its net change over the window — the
 * last status event decides done/reopened/removed, and assignment is compared at both ends, so an
 * unassign undone by a reassign says nothing. The recipient's own changes never show.
 *
 * Sources: the planner's change feed (created / status / deleted) and `board_activity`
 * (assignment, edits and checklist changes), read side by side and never copied into each other.
 */
@Component
class BoardChangesComposer(
    private val boardService: BoardService,
    private val changeEventRepository: BacklogTaskChangeEventRepository,
    private val activityRepository: BoardActivityRepository,
    private val backlogTaskService: BacklogTaskService,
    private val boardCrypto: BoardCryptoService,
    private val displayNames: MemberDisplayNameResolver,
) {

    fun compose(userId: UUID, since: Instant, includeEdits: Boolean): List<BoardChanges> {
        val shared = boardService.listBoardsForUser(userId).filter { it.memberCount > 1 }
        if (shared.isEmpty()) return emptyList()
        val boardIds = shared.map { it.id }

        val events = changeEventRepository
            .findAllByBoardIdInAndOccurredAtGreaterThanEqualOrderByOccurredAtAsc(boardIds, since)
            .groupBy { it.taskId!! }
        val activity = activityRepository
            .findAllByBoardIdInAndOccurredAtGreaterThanEqualOrderByOccurredAtAsc(boardIds, since)
            .groupBy { it.taskId!! }
        val taskIds = events.keys + activity.keys
        if (taskIds.isEmpty()) return emptyList()
        val liveTasks = backlogTaskService.findTasksAcrossBoards(userId, taskIds).associateBy { it.id }

        val pending = taskIds.mapNotNull { taskId ->
            val net = netChange(userId, events[taskId].orEmpty(), activity[taskId].orEmpty(), includeEdits)
                ?: return@mapNotNull null
            val live = liveTasks[taskId]
            if (live?.tutorial == true) return@mapNotNull null
            val title = when {
                net.kind == BoardChange.Kind.REMOVED -> net.snapshot?.let { boardCrypto.decrypt(net.boardId, it) }
                // Moved to a board the user isn't on, or gone without a removal in this window.
                live == null || live.boardId != net.boardId -> null
                else -> live.title
            } ?: return@mapNotNull null
            val subtasks = net.itemCount?.let { count ->
                val items = MarkdownChecklist.items(live?.description)
                BoardChange.Subtasks(count, items.count { it.checked }, items.size)
            }
            PendingChange(net.boardId, net.kind, title, net.actorUserId, net.assigneeUserId, net.at, subtasks)
        }
        if (pending.isEmpty()) return emptyList()

        val names = displayNames.resolve(pending.flatMap { listOfNotNull(it.actorUserId, it.assigneeUserId) })
        val byBoard = pending.groupBy { it.boardId }
        return shared.mapNotNull { board ->
            val changes = byBoard[board.id] ?: return@mapNotNull null
            BoardChanges(
                boardId = board.id,
                boardName = board.name,
                changes = changes.sortedBy { it.at }.map {
                    BoardChange(it.kind, it.title, it.actorUserId?.let(names::get), it.assigneeUserId?.let(names::get), it.subtasks)
                },
            )
        }
    }

    private fun netChange(
        userId: UUID,
        events: List<BacklogTaskChangeEventEntity>,
        activity: List<BoardActivityEntity>,
        includeEdits: Boolean,
    ): Net? {
        val byType = activity.groupBy { it.activityType }
        val candidates = listOfNotNull(
            statusChange(events),
            assignmentChange(userId, byType[BoardActivityType.ASSIGNEE_CHANGED].orEmpty()),
            subtaskChange(userId, byType[BoardActivityType.SUBTASKS_DONE].orEmpty(), BoardChange.Kind.SUBTASKS_DONE),
            subtaskChange(userId, byType[BoardActivityType.SUBTASKS_ADDED].orEmpty(), BoardChange.Kind.SUBTASKS_ADDED),
            if (includeEdits) editChange(byType[BoardActivityType.EDITED].orEmpty()) else null,
        ).filter { it.actorUserId != userId }
        return candidates.minByOrNull { it.kind.ordinal }
    }

    /** The last lifecycle event decides; done → archived is housekeeping, not news. */
    private fun statusChange(events: List<BacklogTaskChangeEventEntity>): Net? {
        val last = events.lastOrNull { !(it.previousStatus == TaskStatus.DONE && it.newStatus == TaskStatus.ARCHIVED) }
            ?: return null
        val kind = when (last.changeType) {
            BacklogTaskChangeType.DELETED -> BoardChange.Kind.REMOVED
            BacklogTaskChangeType.CREATED -> BoardChange.Kind.ADDED
            BacklogTaskChangeType.STATUS_CHANGED -> when (last.newStatus) {
                TaskStatus.DONE -> BoardChange.Kind.COMPLETED
                // An open task archived away is the reversible delete, and what the external API's DELETE does.
                TaskStatus.ARCHIVED -> BoardChange.Kind.REMOVED
                TaskStatus.TODO -> BoardChange.Kind.REOPENED
                null -> return null
            }
            null -> return null
        }
        return Net(kind, last.boardId!!, last.actorUserId, last.occurredAt!!, snapshot = last.taskTitleSnapshot)
    }

    /**
     * Compares whether the task was the user's before and after what others did. "Before" is the
     * start of the window, or the user's own last assignment change in it, since they know about
     * that one; so an unassign undone by a reassign nets out, and so does claiming a task yourself.
     */
    private fun assignmentChange(userId: UUID, changes: List<BoardActivityEntity>): Net? {
        val ownLast = changes.indexOfLast { it.actorUserId == userId }
        val others = changes.drop(ownLast + 1)
        if (others.isEmpty()) return null
        val wasMine = if (ownLast >= 0) changes[ownLast].newAssigneeUserId == userId else changes.first().previousAssigneeUserId == userId
        val last = others.last()
        val isMine = last.newAssigneeUserId == userId
        return when {
            !wasMine && isMine -> Net(BoardChange.Kind.ASSIGNED_YOU, last.boardId!!, last.actorUserId, last.occurredAt!!)
            wasMine && !isMine -> {
                // Who took it away last; the task may have changed hands again after that.
                val takenBy = others.lastOrNull { it.previousAssigneeUserId == userId } ?: last
                val now = last.newAssigneeUserId
                Net(
                    if (now == null) BoardChange.Kind.UNASSIGNED_YOU else BoardChange.Kind.REASSIGNED,
                    last.boardId!!, takenBy.actorUserId, last.occurredAt!!, assigneeUserId = now,
                )
            }
            else -> null
        }
    }

    /**
     * Others' checklist changes of one kind, summed: ticked then unticked (or added then removed)
     * nets out. Credited to the last other member who moved the count up.
     */
    private fun subtaskChange(userId: UUID, changes: List<BoardActivityEntity>, kind: BoardChange.Kind): Net? {
        val others = changes.filter { it.actorUserId != userId }
        val net = others.sumOf { it.itemCount ?: 0 }
        if (net <= 0) return null
        val last = others.last { (it.itemCount ?: 0) > 0 }
        return Net(kind, last.boardId!!, last.actorUserId, others.last().occurredAt!!, itemCount = net)
    }

    private fun editChange(edits: List<BoardActivityEntity>): Net? {
        val last = edits.lastOrNull() ?: return null
        return Net(BoardChange.Kind.EDITED, last.boardId!!, last.actorUserId, last.occurredAt!!)
    }

    private data class Net(
        val kind: BoardChange.Kind,
        val boardId: UUID,
        val actorUserId: UUID?,
        val at: Instant,
        val assigneeUserId: UUID? = null,
        val snapshot: ByteArray? = null,
        val itemCount: Int? = null,
    )

    private data class PendingChange(
        val boardId: UUID,
        val kind: BoardChange.Kind,
        val title: String,
        val actorUserId: UUID?,
        val assigneeUserId: UUID?,
        val at: Instant,
        val subtasks: BoardChange.Subtasks?,
    )
}
