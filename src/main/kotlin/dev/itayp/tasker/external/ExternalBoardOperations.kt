package dev.itayp.tasker.external

import dev.itayp.tasker.ai.access.ReadableBoards
import dev.itayp.tasker.jpa.ApiTokenScope
import dev.itayp.tasker.security.ApiTokenAuthenticationFilter
import dev.itayp.tasker.service.BacklogTaskCategoryService
import dev.itayp.tasker.service.BacklogTaskTagService
import dev.itayp.tasker.service.BoardMembershipService
import dev.itayp.tasker.service.BoardService
import dev.itayp.tasker.service.UserSettingsService
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Reference data a caller needs before writing: which boards exist, and what categories/tags are
 * valid on them. Read-only: boards are created and administered through the app.
 *
 * Shared by the REST controllers and any other external surface, so validation and wording live
 * in one place. Refusals are thrown as [ExternalApiProblem]. `readable` is which boards the surface may
 * show its caller, as in [ExternalTaskOperations].
 */
@Component
class ExternalBoardOperations(
    private val boardService: BoardService,
    private val boardMembershipService: BoardMembershipService,
    private val categoryService: BacklogTaskCategoryService,
    private val tagService: BacklogTaskTagService,
    private val userSettingsService: UserSettingsService,
) {

    /**
     * Identity and context for the calling token. Doubles as the cheapest way to verify a token
     * works, and, more usefully, tells a caller the user's time zone, without which it cannot
     * turn "tomorrow" into the right `YYYY-MM-DD`.
     */
    fun me(userId: UUID, authorities: Set<String>): ExternalMeResponse {
        val settings = userSettingsService.getOrCreate(userId)
        val scope = when {
            ApiTokenAuthenticationFilter.EXTERNAL_PLAN in authorities -> ApiTokenScope.PLAN
            ApiTokenAuthenticationFilter.EXTERNAL_WRITE in authorities -> ApiTokenScope.WRITE
            else -> ApiTokenScope.READ
        }
        return ExternalMeResponse(
            userId = userId.toString(),
            displayName = settings.displayName,
            timeZone = settings.timeZone,
            preferredLanguage = settings.preferredLanguage,
            // Null only when the user somehow belongs to no board; write calls would 422 too.
            defaultBoardId = boardService.listBoardsForUser(userId).firstOrNull()?.id?.toString(),
            tokenScope = scope,
        )
    }

    /** The user's boards. The first is the default one that write calls target when none is named. */
    fun listBoards(userId: UUID, readable: ReadableBoards): List<ExternalBoardResponse> =
        boardService.listBoardsForUser(userId)
            .withIndex()
            .filter { (_, board) -> board.id in readable }
            .map { (index, board) -> board.toExternalResponse(isDefault = index == 0) }

    /** Categories, across every board unless [board] narrows it. Each carries its `boardId`. */
    fun listCategories(userId: UUID, board: String?, readable: ReadableBoards): List<ExternalCategoryResponse> =
        resolveBoardIds(userId, board, readable)
            .flatMap { categoryService.getCategories(userId, it) }
            .map { it.toExternalResponse() }

    /** Tags, across every board unless [board] narrows it. Each carries its `boardId`. */
    fun listTags(userId: UUID, board: String?, readable: ReadableBoards): List<ExternalBoardTagResponse> =
        resolveBoardIds(userId, board, readable)
            .flatMap { tagService.getTags(userId, it) }
            .map { it.toExternalBoardTagResponse() }

    /** A board the user isn't on is the usual uniform 403, whatever [readable] says. */
    private fun resolveBoardIds(userId: UUID, board: String?, readable: ReadableBoards): List<UUID> {
        if (board == null) return boardService.listBoardsForUser(userId).map { it.id }.filter { it in readable }
        val id = board.toUuidOrNull() ?: badRequest("'board' is not a valid id.")
        boardMembershipService.requireMember(userId, id)
        if (id !in readable) unprocessable("$id is $AI_OFF_ON_BOARD")
        return listOf(id)
    }
}
