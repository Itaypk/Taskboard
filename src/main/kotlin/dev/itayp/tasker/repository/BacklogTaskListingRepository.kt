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
    /** null = every status except archived. */
    val status: TaskStatus? = null,
    val priority: TaskPriority? = null,
    val includeHidden: Boolean = true,
    /** When set, drops tasks whose `relevant_from` is after this day (the To Do view's rule). */
    val relevantOn: LocalDate? = null,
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
        if (criteria.boardIds.isEmpty() || limit == 0) return emptyList()

        val clauses = mutableListOf("t.boardId IN :boardIds")
        val params = mutableMapOf<String, Any>("boardIds" to criteria.boardIds)
        if (criteria.status == null) {
            clauses += "t.status <> :archived"
            params["archived"] = TaskStatus.ARCHIVED
        } else {
            clauses += "t.status = :status"
            params["status"] = criteria.status
        }
        criteria.priority?.let {
            clauses += "t.priority = :priority"
            params["priority"] = it
        }
        if (!criteria.includeHidden) clauses += "t.hiddenFromAssistant = false"
        criteria.relevantOn?.let {
            clauses += "(t.relevantFrom IS NULL OR t.relevantFrom <= :relevantOn)"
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
