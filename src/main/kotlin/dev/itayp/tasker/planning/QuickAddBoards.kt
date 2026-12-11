package dev.itayp.tasker.planning

import dev.itayp.tasker.ai.access.AiAccessService
import dev.itayp.tasker.model.BoardSummary
import dev.itayp.tasker.service.BoardService
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * The boards a quick-add capture can land on, from one user's point of view. A capture saves to its
 * own board (the one open in the web UI, else the user's default board) unless the user names
 * another one for an item ("add milk to Home"), which the model reports as that item's `board_id`.
 *
 * Only [routable] boards are offered to the model: like the planner's `create_task`, a board where a
 * member opted out of AI is never shown to it, so it can't be named either.
 */
class QuickAddBoards(
    /** Every board the user belongs to, default (oldest membership) first. */
    val all: List<BoardSummary>,
    /** The boards the model may see and route to. Empty when the user has a single board. */
    val routable: List<BoardSummary>,
) {
    /** Whether the user has more than one board, which is when a draft names its board. */
    val multiple: Boolean get() = all.size > 1

    /** The board a capture with no board of its own saves to. Null only when nothing was loaded. */
    val defaultBoardId: UUID? get() = all.firstOrNull()?.id

    fun nameOf(boardId: UUID): String? = all.firstOrNull { it.id == boardId }?.name

    /**
     * The board an item asked for, when it is a routable board other than [captureBoard] (the
     * capture's own board, null for the default one); null otherwise, which means "the capture's
     * board". Anything the model made up, or a board it can't see, falls back the same way.
     */
    fun route(requested: String?, captureBoard: UUID?): UUID? {
        val id = requested?.trim()?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return null
        if (routable.none { it.id == id }) return null
        return id.takeIf { it != (captureBoard ?: defaultBoardId) }
    }

    companion object {
        val NONE = QuickAddBoards(emptyList(), emptyList())
    }
}

@Component
class QuickAddBoardsProvider(
    private val boardService: BoardService,
    private val aiAccessService: AiAccessService,
) {
    fun forUser(userId: UUID): QuickAddBoards {
        val all = boardService.listBoardsForUser(userId)
        if (all.size <= 1) return QuickAddBoards(all, emptyList())
        val allowed = aiAccessService.aiAllowedBoardIds(userId)
        return QuickAddBoards(all, all.filter { it.id in allowed })
    }
}
