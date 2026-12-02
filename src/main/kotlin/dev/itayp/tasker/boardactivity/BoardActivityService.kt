package dev.itayp.tasker.boardactivity

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Records assignment changes, edits and checklist changes on boards (#427), which the planner's change feed
 * (`BacklogTaskChangeService`) leaves out on purpose. Only the daily digest reads this, and it only
 * looks a week back, so rows are pruned after [RETENTION].
 */
@Service
class BoardActivityService(
    private val repository: BoardActivityRepository,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(BoardActivityService::class.java)

    /** No-op when the assignee didn't change. */
    @Transactional
    fun recordAssigneeChange(boardId: UUID, actorUserId: UUID, taskId: UUID, previous: UUID?, new: UUID?) {
        if (previous == new) return
        repository.save(BoardActivityEntity().apply {
            this.boardId = boardId
            this.taskId = taskId
            this.actorUserId = actorUserId
            activityType = BoardActivityType.ASSIGNEE_CHANGED
            previousAssigneeUserId = previous
            newAssigneeUserId = new
            occurredAt = clock.instant()
        })
    }

    @Transactional
    fun recordEdit(boardId: UUID, actorUserId: UUID, taskId: UUID) {
        repository.save(BoardActivityEntity().apply {
            this.boardId = boardId
            this.taskId = taskId
            this.actorUserId = actorUserId
            activityType = BoardActivityType.EDITED
            occurredAt = clock.instant()
        })
    }

    /** One row per kind of checklist change whose net count isn't zero. */
    @Transactional
    fun recordSubtaskChanges(boardId: UUID, actorUserId: UUID, taskId: UUID, changes: SubtaskChanges) {
        listOf(BoardActivityType.SUBTASKS_DONE to changes.done, BoardActivityType.SUBTASKS_ADDED to changes.added)
            .filter { (_, count) -> count != 0 }
            .forEach { (type, count) ->
                repository.save(BoardActivityEntity().apply {
                    this.boardId = boardId
                    this.taskId = taskId
                    this.actorUserId = actorUserId
                    activityType = type
                    itemCount = count
                    occurredAt = clock.instant()
                })
            }
    }

    @Transactional
    @Scheduled(cron = "0 15 3 * * *", zone = "UTC")
    fun prune() {
        val removed = repository.deleteOlderThan(clock.instant().minus(RETENTION))
        if (removed > 0) log.info("Pruned {} board activity rows", removed)
    }

    companion object {
        val RETENTION: Duration = Duration.ofDays(30)
    }
}
