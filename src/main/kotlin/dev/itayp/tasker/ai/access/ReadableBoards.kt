package dev.itayp.tasker.ai.access

import java.util.UUID

/**
 * Which of a user's boards a caller may be shown. For a connected
 * assistant that's [AiAccessService.externalAiAllowedBoardIds]: a board where any member turned
 * connected assistants off is left out, because its tasks are that member's data too. A plain script acting for the user sees [ALL].
 *
 * It narrows reads only. Membership is still checked by the services, so this never grants anything.
 */
class ReadableBoards private constructor(private val ids: Set<UUID>?) {

    operator fun contains(boardId: UUID): Boolean = ids == null || boardId in ids

    companion object {
        val ALL = ReadableBoards(null)
        val NONE = ReadableBoards(emptySet())

        fun only(ids: Set<UUID>) = ReadableBoards(ids)
    }
}
