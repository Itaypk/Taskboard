package dev.itayp.tasker.service

import dev.itayp.tasker.crypto.BoardCryptoService
import dev.itayp.tasker.jpa.toDomain
import dev.itayp.tasker.model.BacklogTask
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.repository.BacklogTaskRepository
import org.slf4j.LoggerFactory
import org.springframework.data.domain.Limit
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/** Matching tasks, best first. [truncated] says there were more than the search returns. */
data class TaskSearchResult(val tasks: List<BacklogTask>, val truncated: Boolean)

/**
 * The app's own task search (#236): every board the user is on, every status, archived included.
 * Not an AI read path, so tasks hidden from the assistant are found too.
 *
 * Titles and descriptions are encrypted at rest, so matching happens in memory over the user's
 * decrypted tasks, like the external API's `q`. Bounded by the per-board task limits (#431).
 */
@Service
class TaskSearchService(
    private val backlogTaskService: BacklogTaskService,
    private val backlogTaskRepository: BacklogTaskRepository,
    private val boardMembershipService: BoardMembershipService,
    private val boardCrypto: BoardCryptoService,
) {
    private val log = LoggerFactory.getLogger(TaskSearchService::class.java)

    /**
     * Tasks whose title or description contains every word of [query], in any order. Open ones come
     * first, then done, then archived; within a status, title matches first, then the latest changed.
     * A blank [query] finds nothing.
     */
    @Transactional(readOnly = true)
    fun search(userId: UUID, query: String): TaskSearchResult {
        val words = query.lowercase().split(WHITESPACE).filter { it.isNotEmpty() }
        if (words.isEmpty()) return TaskSearchResult(emptyList(), truncated = false)

        val matches = backlogTaskService.listTasks(
            userId = userId,
            boardId = null,
            statuses = TaskStatus.entries.toSet(),
            priorities = emptySet(),
            hideFutureDated = false,
            includeHidden = true,
        ).mapNotNull { task -> match(task, words) }

        log.debug("Task search matched {} tasks", matches.size)
        return TaskSearchResult(
            tasks = matches.sortedWith(BEST_FIRST).take(MAX_RESULTS).map { it.task },
            truncated = matches.size > MAX_RESULTS,
        )
    }

    /** The tasks most recently marked done, on any board: what the search offers before anything is typed. */
    @Transactional(readOnly = true)
    fun recentlyDone(userId: UUID): List<BacklogTask> {
        val boardIds = boardMembershipService.listBoardIds(userId)
        if (boardIds.isEmpty()) return emptyList()
        return backlogTaskRepository
            .findLatestChanged(boardIds, TaskStatus.DONE, Limit.of(MAX_RECENT))
            .map { it.toDomain(boardCrypto) }
    }

    private fun match(task: BacklogTask, words: List<String>): Match? {
        val title = task.title.lowercase()
        if (words.all { it in title }) return Match(task, inTitle = true)
        val description = task.description?.lowercase() ?: return null
        return if (words.all { it in title || it in description }) Match(task, inTitle = false) else null
    }

    private class Match(val task: BacklogTask, val inTitle: Boolean) {
        val changedAt: Instant = task.updatedAt ?: task.createdAt
    }

    private companion object {
        const val MAX_RESULTS = 50
        const val MAX_RECENT = 5
        val WHITESPACE = Regex("\\s+")

        // TaskStatus is declared in display order: to do, done, archived.
        val BEST_FIRST = compareBy<Match> { it.task.status }
            .thenByDescending { it.inTitle }
            .thenByDescending { it.changedAt }
    }
}
