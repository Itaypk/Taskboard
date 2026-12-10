package dev.itayp.tasker.taskexport

import dev.itayp.tasker.crypto.BoardCryptoService
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.repository.BacklogTaskCategoryRepository
import dev.itayp.tasker.repository.BacklogTaskRepository
import dev.itayp.tasker.taskimport.PortableProject
import dev.itayp.tasker.taskimport.PortableTask
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.util.Locale
import java.util.UUID

/**
 * Reads a board into the common [PortableProject] for the export writers: every task, closed ones
 * included (a writer decides what its format can hold), in board order, and every category, empty
 * ones included. Seeded tutorial tasks are left out; they teach the product and aren't the user's.
 *
 * Fields with no place in the model (assignee, "available from", hidden-from-assistant) aren't read.
 * Membership is the caller's to check.
 */
@Component
class BoardProjectReader(
    private val taskRepository: BacklogTaskRepository,
    private val categoryRepository: BacklogTaskCategoryRepository,
    private val boardCrypto: BoardCryptoService,
) {

    @Transactional(readOnly = true)
    fun read(boardId: UUID, boardName: String): PortableProject {
        val categories = categoryRepository.findAllByBoardId(boardId).mapNotNull { it.label }
        val tasks = taskRepository.findAllByBoardIdOrderBySortKeyAsc(boardId).filterNot { it.tutorial }.map { task ->
            PortableTask(
                title = boardCrypto.decrypt(boardId, task.title).orEmpty(),
                description = boardCrypto.decrypt(boardId, task.description),
                group = task.category?.label,
                labels = task.tags.mapNotNull { it.label }.sortedBy { it.lowercase(Locale.ROOT) },
                priority = task.priority,
                status = task.status ?: TaskStatus.TODO,
                deadline = task.deadline,
                estimatedMinutes = task.estimatedMinutes,
                recurrence = task.recurrence,
                url = task.url,
            )
        }
        return PortableProject(name = boardName, tasks = tasks, groups = categories)
    }
}
