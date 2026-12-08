package dev.itayp.tasker.repository

import dev.itayp.tasker.jpa.BacklogTaskEntity
import dev.itayp.tasker.model.TaskPriority
import dev.itayp.tasker.model.TaskStatus
import jakarta.persistence.EntityManager
import java.time.LocalDate
import java.util.UUID

/**
 * The plaintext filters a task listing can push into SQL. Titles, descriptions and tag labels are
 * encrypted at rest, so free-text and tag filters can't be here.
 */
data class TaskListingCriteria(
    val boardIds: Collection<UUID>,
    /** Must not be empty. */
    val statuses: Set<TaskStatus>,
    /** Empty = any priority. */
    val priorities: Set<TaskPriority> = emptySet(),
    val includeHidden: Boolean = true,
    /** When set, drops `TODO` tasks whose `relevant_from` is after this day (the To Do view's rule). */
    val todoRelevantOn: LocalDate? = null,
)

/** Paged task listing for the external API (#453), as a repository fragment of [BacklogTaskRepository]. */
interface BacklogTaskListingRepository {
    /**
     * Tasks matching [criteria], ordered by `sort_key` (then id, so pages are stable), skipping
     * [offset] rows and returning at most [limit] (all of them when null).
     */
    fun findListing(criteria: TaskListingCriteria, offset: Int, limit: Int?): List<BacklogTaskEntity>
}

/**
 * Builds the query with only the clauses a request needs, rather than `:param IS NULL OR …`,
 * which Postgres can refuse when it can't infer a null parameter's type.
 */
class BacklogTaskListingRepositoryImpl(
    private val entityManager: EntityManager,
) : BacklogTaskListingRepository {

    override fun findListing(criteria: TaskListingCriteria, offset: Int, limit: Int?): List<BacklogTaskEntity> {
        if (criteria.boardIds.isEmpty() || criteria.statuses.isEmpty() || limit == 0) return emptyList()

        val clauses = mutableListOf("t.boardId IN :boardIds", "t.status IN :statuses")
        val params = mutableMapOf<String, Any>("boardIds" to criteria.boardIds, "statuses" to criteria.statuses)
        if (criteria.priorities.isNotEmpty()) {
            clauses += "t.priority IN :priorities"
            params["priorities"] = criteria.priorities
        }
        if (!criteria.includeHidden) clauses += "t.hiddenFromAssistant = false"
        criteria.todoRelevantOn?.let {
            clauses += "(t.status <> :todo OR t.relevantFrom IS NULL OR t.relevantFrom <= :relevantOn)"
            params["todo"] = TaskStatus.TODO
            params["relevantOn"] = it
        }

        val jpql = "SELECT t FROM BacklogTaskEntity t WHERE ${clauses.joinToString(" AND ")} ORDER BY t.sortKey, t.id"
        val query = entityManager.createQuery(jpql, BacklogTaskEntity::class.java)
        params.forEach { (name, value) -> query.setParameter(name, value) }
        query.firstResult = offset
        limit?.let { query.maxResults = it }
        return query.resultList
    }
}
