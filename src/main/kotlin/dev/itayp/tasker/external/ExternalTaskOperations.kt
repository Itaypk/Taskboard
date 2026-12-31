package dev.itayp.tasker.external

import dev.itayp.tasker.ai.access.ReadableBoards
import dev.itayp.tasker.model.BacklogTask
import dev.itayp.tasker.model.TagColor
import dev.itayp.tasker.model.TaskPriority
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.model.request.CreateBacklogTaskRequest
import dev.itayp.tasker.model.request.RecurrenceInput
import dev.itayp.tasker.model.request.TagInput
import dev.itayp.tasker.model.request.TaskUrl
import dev.itayp.tasker.model.request.UpdateBacklogTaskRequest
import dev.itayp.tasker.model.request.toInput
import dev.itayp.tasker.model.request.validationError
import dev.itayp.tasker.service.BacklogTaskCategoryService
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.BoardMembershipService
import dev.itayp.tasker.service.BoardService
import dev.itayp.tasker.service.TaskEditConflictException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.util.UUID

/**
 * The external task operations, shared by the REST controller and any other external surface.
 * Argument validation and DTO shaping only: all authorization and business rules stay in the
 * existing services, each of which opens with `BoardMembershipService.requireMember`, so a token
 * cannot reach a board its owner isn't on. Refusals are thrown as [ExternalApiProblem].
 *
 * Differences from `/api/v1/boards/{boardId}/tasks`, all deliberate:
 * - board id is optional everywhere (defaults to the user's default board / spans all boards on read)
 * - [updateTask] is a genuine partial update; the SPA's `PUT` is a full replace
 * - [completeTask] and [archiveTask] are single-purpose actions rather than status writes
 * - free-text search via [TaskQuery.q]
 * - no hard delete: archive is the reversible equivalent and the right default for a script
 * - [updateTask] can be made conditional on the version the caller read
 *
 * `readable` is which boards the surface may show its caller (an AI assistant isn't shown one where a
 * owner turned connected assistants off). It has no default, so each surface has to decide. Tasks elsewhere
 * can't be read, changed or echoed back; adding a new one there is fine, since that shows nothing.
 */
@Component
class ExternalTaskOperations(
    private val backlogTaskService: BacklogTaskService,
    private val boardMembershipService: BoardMembershipService,
    private val boardService: BoardService,
    private val categoryService: BacklogTaskCategoryService,
) {

    /** Filters for [listTasks]. Statuses and priorities are lowercase names; empty means the default. */
    data class TaskQuery(
        val board: String? = null,
        val statuses: List<String> = emptyList(),
        val q: String? = null,
        val tag: String? = null,
        val priorities: List<String> = emptyList(),
        val includeHidden: Boolean = false,
        val limit: Int = DEFAULT_LIMIT,
        val offset: Int = 0,
    )

    fun listTasks(userId: UUID, query: TaskQuery, readable: ReadableBoards): ExternalTaskListResponse {
        val statusValues = listValues(query.statuses)
        statusValues.firstOrNull { it !in STATUS_VALUES }?.let {
            badRequest("Unknown status '$it'. Allowed: ${STATUS_VALUES.joinToString()} (comma-separated for several).")
        }
        val statusFilter = parseStatusFilter(statusValues)
        val priorityValues = listValues(query.priorities)
        priorityValues.firstOrNull { it !in TaskPriority.allowedValues }?.let {
            badRequest("Unknown priority '$it'. Allowed: ${TaskPriority.allowedValues.joinToString()} (comma-separated for several).")
        }
        val priorityFilter = priorityValues.mapTo(mutableSetOf()) { TaskPriority.valueOf(it.uppercase()) }
        val effectiveLimit = query.limit.coerceIn(1, MAX_LIMIT)
        val effectiveOffset = query.offset.coerceAtLeast(0)

        val boardId = query.board?.let { it.toUuidOrNull() ?: badRequest("'board' is not a valid id.") }
        if (boardId != null) {
            boardMembershipService.requireMember(userId, boardId)
            if (boardId !in readable) unprocessable("$boardId is $AI_OFF_ON_BOARD")
        }

        // Cross-board is the default: a caller asking "what's on my plate" shouldn't have to
        // enumerate boards first. Assistant-hidden tasks stay out unless includeHidden opts in.
        fun fetch(offset: Int, limit: Int?) = backlogTaskService.listTasks(
            userId, boardId,
            statuses = statusFilter.statuses,
            priorities = priorityFilter,
            hideFutureDated = statusFilter.hideFutureDated,
            includeHidden = query.includeHidden,
            offset = offset,
            limit = limit,
            readable = readable,
        )

        val page: List<BacklogTask>
        val truncated: Boolean
        if (query.q.isNullOrBlank() && query.tag.isNullOrBlank()) {
            // Everything else is a plaintext column, so the database pages and only the page is
            // decrypted. One extra row tells us whether there's more, without a count query.
            val fetched = fetch(effectiveOffset, effectiveLimit + 1)
            page = fetched.take(effectiveLimit)
            truncated = fetched.size > effectiveLimit
        } else {
            // Titles, descriptions and tag labels are encrypted at rest, so these filters can't be
            // pushed into SQL, the same reason the planner's backlog search filters in memory.
            // Bounded by the per-board task limits (#431).
            var tasks = fetch(0, null)
            if (!query.q.isNullOrBlank()) {
                val needle = query.q.trim().lowercase()
                tasks = tasks.filter { task ->
                    task.title.lowercase().contains(needle) ||
                        task.description?.lowercase()?.contains(needle) == true
                }
            }
            if (!query.tag.isNullOrBlank()) {
                val wanted = query.tag.trim().lowercase()
                tasks = tasks.filter { task -> task.tags.any { it.label.lowercase() == wanted } }
            }
            page = tasks.drop(effectiveOffset).take(effectiveLimit)
            truncated = effectiveOffset + page.size < tasks.size
        }

        val names = boardNames(userId)
        return ExternalTaskListResponse(
            tasks = page.map { it.toExternalResponse(names[it.boardId] ?: "") },
            count = page.size,
            truncated = truncated,
        )
    }

    /**
     * Like the list, hides assistant-hidden tasks unless [includeHidden], so the flag means the
     * same on every read. The refusal says why, so a caller holding the id (from a plan read with
     * `includeHidden`) knows how to get it.
     */
    fun getTask(userId: UUID, id: UUID, includeHidden: Boolean, readable: ReadableBoards): ExternalTaskResponse {
        val task = findReadable(userId, id, readable)
        if (task.hiddenFromAssistant && !includeHidden) {
            notFound("Task $id is hidden from assistants by the user. Pass includeHidden=true only if the user asked you to work with it.")
        }
        return response(task, userId)
    }

    fun createTask(userId: UUID, request: ExternalCreateTaskRequest, readable: ReadableBoards): ExternalTaskResponse {
        val title = request.title?.trim()
        if (title.isNullOrEmpty()) badRequest("'title' is required and must not be blank.")

        val boardId = if (request.boardId != null) {
            request.boardId.toUuidOrNull() ?: badRequest("'boardId' is not a valid id.")
        } else {
            // resolveDefaultBoard throws when the user belongs to no board at all.
            runCatching { boardMembershipService.resolveDefaultBoard(userId) }.getOrNull()
                ?: unprocessable("You have no boards yet. Create one in the app first.")
        }

        // requireMember runs inside the category service, so an unauthorized board id is rejected
        // here before we ever reach createTask.
        val categories = categoryService.getCategories(userId, boardId)
        val categoryId = if (request.categoryId != null) {
            val parsed = request.categoryId.toUuidOrNull() ?: badRequest("'categoryId' is not a valid id.")
            if (categories.none { category -> category.id == parsed }) {
                unprocessable("Category $parsed does not exist on board $boardId.")
            }
            parsed
        } else {
            // Default to the board's first category so a bare {"title": "..."} call works.
            categories.firstOrNull()?.id
                ?: unprocessable("Board $boardId has no categories. Create one in the app first.")
        }

        request.priority?.let {
            if (it.lowercase() !in TaskPriority.allowedValues) {
                badRequest("Unknown priority '$it'. Allowed: ${TaskPriority.allowedValues.joinToString()}.")
            }
        }
        validateEstimate(request.estimatedMinutes)
        validateDate(request.deadline, "deadline")
        validateDate(request.relevantFrom, "relevantFrom")
        validateRecurrence(request.recurrence)
        if (request.recurrence != null && !request.deadline.isNullOrBlank()) badRequest(DEADLINE_WITH_RECURRENCE)
        validateUrl(request.url)

        val created = backlogTaskService.createTask(
            userId, boardId,
            CreateBacklogTaskRequest(
                title = title,
                description = request.description,
                url = request.url,
                priority = request.priority?.lowercase(),
                deadline = request.deadline,
                estimatedMinutes = request.estimatedMinutes,
                status = TaskStatus.TODO.name.lowercase(),
                categoryId = categoryId.toString(),
                tags = toTagInputs(request.tags),
                relevantFrom = request.relevantFrom,
                hiddenFromAssistant = request.hiddenFromAssistant ?: false,
                recurrence = request.recurrence,
            ),
        )
        logger.info("External API created task {} on board {}", created.id, boardId)
        // The caller knows what it just wrote, but not the names of what was already there.
        if (created.boardId !in readable) return created.toExternalResponse(boardName = "").copy(categoryLabel = "")
        return response(created, userId)
    }

    /**
     * Partial update. Reads the task, overlays only what the request actually carries, and hands a
     * complete request to `updateTask`: the same read-merge-write shape
     * `BacklogTaskService.markDone` already uses internally, so the full-replace service contract
     * stays untouched.
     *
     * [expectedVersion] (optional) makes the write conditional on the version the caller read (#450):
     * a mismatch throws [StaleTaskVersionException] and changes nothing. Without it the merge is still
     * pinned to the version read here, so a change landing between that read and the write is a
     * 409 (safe to retry) instead of being overwritten with the stale values this method merged in.
     */
    fun updateTask(
        userId: UUID,
        id: UUID,
        expectedVersion: Long?,
        request: ExternalUpdateTaskRequest,
        readable: ReadableBoards,
    ): ExternalTaskResponse {
        val current = findReadable(userId, id, readable)
        if (expectedVersion != null && expectedVersion != current.version) {
            throw StaleTaskVersionException(id, current.version)
        }

        if (request.title != null && request.title.isBlank()) badRequest("'title' must not be blank.")

        val clear = request.clear.orEmpty().map { it.trim() }.toSet()
        val unknownClear = clear - ExternalUpdateTaskRequest.CLEARABLE_FIELDS
        if (unknownClear.isNotEmpty()) {
            badRequest(
                "Cannot clear ${unknownClear.joinToString()}. " +
                    "Clearable fields: ${ExternalUpdateTaskRequest.CLEARABLE_FIELDS.joinToString()}.",
            )
        }

        request.priority?.let {
            if (it.lowercase() !in TaskPriority.allowedValues) {
                badRequest("Unknown priority '$it'. Allowed: ${TaskPriority.allowedValues.joinToString()}.")
            }
        }
        val newStatus = request.status?.let {
            parseTaskStatus(it) ?: badRequest(
                "Unknown status '$it'. Allowed: ${TaskStatus.entries.joinToString { s -> s.name.lowercase() }}.",
            )
        } ?: current.status
        validateEstimate(request.estimatedMinutes)
        validateDate(request.deadline, "deadline")
        validateDate(request.relevantFrom, "relevantFrom")
        validateRecurrence(request.recurrence)
        validateDeadlineAgainstRule(request, clear, current)
        request.url?.let { validateUrl(it, current.url) }

        val categoryId = if (request.categoryId != null) {
            val parsed = request.categoryId.toUuidOrNull() ?: badRequest("'categoryId' is not a valid id.")
            if (categoryService.getCategories(userId, current.boardId).none { c -> c.id == parsed }) {
                unprocessable("Category $parsed does not exist on board ${current.boardId}.")
            }
            parsed
        } else {
            current.category.id
        }

        val merged = UpdateBacklogTaskRequest(
            title = request.title?.trim() ?: current.title,
            description = pick("description", clear, request.description, current.description),
            url = pick("url", clear, request.url, current.url),
            priority = pick("priority", clear, request.priority?.lowercase(), current.priority?.name?.lowercase()),
            deadline = pick("deadline", clear, request.deadline, current.deadline?.toString()),
            estimatedMinutes = pick("estimatedMinutes", clear, request.estimatedMinutes, current.estimatedMinutes),
            status = newStatus.name.lowercase(),
            categoryId = categoryId.toString(),
            tags = when {
                "tags" in clear -> emptyList()
                request.tags != null -> toTagInputs(request.tags)
                else -> current.tags.map { TagInput(it.id.toString(), it.label, it.colorId.name.lowercase()) }
            },
            relevantFrom = pick("relevantFrom", clear, request.relevantFrom, current.relevantFrom?.toString()),
            hiddenFromAssistant = request.hiddenFromAssistant ?: current.hiddenFromAssistant,
            recurrence = when {
                "recurrence" in clear -> null
                request.recurrence != null -> request.recurrence
                else -> current.recurrence?.toInput()
            },
            version = current.version,
        )

        val updated = try {
            backlogTaskService.updateTask(userId, current.boardId, id, merged)
        } catch (_: TaskEditConflictException) {
            val latest = backlogTaskService.findTask(userId, id)?.version
            if (expectedVersion != null) throw StaleTaskVersionException(id, latest)
            conflict("Task $id changed while this update was being applied. Nothing was saved; send the same request again.")
        }
        logger.info("External API updated task {}", id)
        return response(updated, userId)
    }

    /** Idempotent: completing an already-done task succeeds and returns it unchanged. */
    fun completeTask(userId: UUID, id: UUID, readable: ReadableBoards): ExternalTaskResponse {
        findReadable(userId, id, readable)
        val task = backlogTaskService.markDone(userId, id) ?: taskNotFound(id)
        logger.info("External API completed task {}", id)
        return response(task, userId)
    }

    /** The reversible delete. There is no hard delete on this API by design. */
    fun archiveTask(userId: UUID, id: UUID, readable: ReadableBoards): ExternalTaskResponse {
        findReadable(userId, id, readable)
        val task = backlogTaskService.archive(userId, id) ?: taskNotFound(id)
        logger.info("External API archived task {}", id)
        return response(task, userId)
    }

    private fun findReadable(userId: UUID, id: UUID, readable: ReadableBoards): BacklogTask {
        val task = backlogTaskService.findTask(userId, id) ?: taskNotFound(id)
        if (task.boardId !in readable) unprocessable("Task $id is on $AI_OFF_ON_BOARD")
        return task
    }

    private fun response(task: BacklogTask, userId: UUID): ExternalTaskResponse =
        task.toExternalResponse(boardNames(userId)[task.boardId] ?: "")

    private fun boardNames(userId: UUID): Map<UUID, String> =
        boardService.listBoardsForUser(userId).associate { it.id to it.name }

    /** null → unchanged, listed in `clear` → unset, otherwise → the new value. */
    private fun <T> pick(field: String, clear: Set<String>, incoming: T?, current: T?): T? =
        when {
            field in clear -> null
            incoming != null -> incoming
            else -> current
        }

    private fun toTagInputs(labels: List<String>?): List<TagInput> =
        labels.orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .map { TagInput(id = null, label = it, colorId = defaultColorFor(it)) }

    /**
     * Color for a tag the caller invented. Derived from the label so the same tag name always
     * gets the same color, and so a batch of new tags doesn't come out monochrome. Only used
     * when no tag with that label already exists: `resolveOrCreateTags` matches by label first.
     */
    private fun defaultColorFor(label: String): String {
        val colors = TagColor.entries
        val index = Math.floorMod(label.lowercase().hashCode(), colors.size)
        return colors[index].name.lowercase()
    }

    /** Which statuses a list request asked for, and whether the To Do view's future-dated rule applies. */
    private data class StatusFilter(val statuses: Set<TaskStatus>, val hideFutureDated: Boolean)

    private fun listValues(raw: List<String>): List<String> =
        raw.map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    /**
     * [values] are already checked against [STATUS_VALUES]. `todo` (the default) hides future-dated
     * tasks, as the board's To Do column does; `all` means everything except archived and shows
     * them, so it wins when both are listed.
     */
    private fun parseStatusFilter(values: List<String>): StatusFilter {
        if (values.isEmpty()) return StatusFilter(setOf(TaskStatus.TODO), hideFutureDated = true)
        val statuses = values.flatMapTo(mutableSetOf()) { value ->
            when (value) {
                "all" -> TaskStatus.entries.filter { it != TaskStatus.ARCHIVED }
                else -> listOf(TaskStatus.valueOf(value.uppercase()))
            }
        }
        return StatusFilter(statuses, hideFutureDated = "todo" in values && "all" !in values)
    }

    private fun parseTaskStatus(raw: String): TaskStatus? =
        TaskStatus.entries.find { it.name.equals(raw, ignoreCase = true) }

    private fun validateDate(raw: String?, field: String) {
        if (raw.isNullOrBlank()) return
        if (!DATE_PATTERN.matches(raw)) badRequest("'$field' must be YYYY-MM-DD.")
        if (runCatching { LocalDate.parse(raw) }.isFailure) badRequest("'$field' is not a real date: $raw.")
    }

    /**
     * A recurring task's deadline is always derived from its rule, and the service ignores any other.
     * So a deadline the caller asked for, or asked to clear, is refused rather than dropped. Sending
     * back the deadline it already has, with the schedule untouched, asks for nothing and is fine.
     */
    private fun validateDeadlineAgainstRule(request: ExternalUpdateTaskRequest, clear: Set<String>, current: BacklogTask) {
        val rule = if ("recurrence" in clear) null else request.recurrence ?: current.recurrence?.toInput()
        if (rule == null) return
        if ("deadline" in clear) {
            if (rule.dueWithinDays != null) {
                badRequest(
                    "This task repeats, and its deadline comes from recurrence.dueWithinDays. To remove it, " +
                        "send the 'recurrence' again without dueWithinDays.",
                )
            }
            return
        }
        if (request.deadline.isNullOrBlank()) return
        val scheduleUntouched = request.recurrence == null && request.relevantFrom == null && "relevantFrom" !in clear
        if (scheduleUntouched && request.deadline == current.deadline?.toString()) return
        badRequest(DEADLINE_WITH_RECURRENCE)
    }

    private fun validateEstimate(minutes: Int?) {
        if (minutes != null && minutes < 1) {
            badRequest("'estimatedMinutes' must be at least 1. For no estimate, leave it out when creating, or clear it when updating.")
        }
    }

    /**
     * Checked here, like [validateRecurrence], so an agent gets an instructional detail rather than
     * the terse message `BacklogTaskService` raises for the SPA. [current] is the stored link: an
     * update may carry an in-app tutorial link back unchanged, which the service accepts.
     */
    private fun validateUrl(url: String?, current: String? = null) {
        if (!TaskUrl.isAcceptable(url, current)) badRequest("'url' must start with http:// or https://, or be omitted.")
    }

    private fun validateRecurrence(input: RecurrenceInput?) {
        input?.validationError()?.let {
            badRequest(
                "Invalid 'recurrence': $it Shapes: {kind: EVERY_N_DAYS|EVERY_N_MONTHS, every}, " +
                    "{kind: WEEKLY, day: 1-7}, {kind: MONTHLY, day: 1-31}, {kind: YEARLY, month, day}; " +
                    "optional dueWithinDays 0-365.",
            )
        }
    }

    /**
     * `findTask` spans every board the caller belongs to, so "not found" and "not yours" are the
     * same answer here. The detail says so rather than leaving a caller to retry the same id
     * against each board.
     */
    private fun taskNotFound(id: UUID): Nothing =
        throw ExternalApiProblem(HttpStatus.NOT_FOUND, "No task $id on any board you are a member of.")

    companion object {
        private val logger = LoggerFactory.getLogger(ExternalTaskOperations::class.java)
        const val DEFAULT_LIMIT = 50
        const val MAX_LIMIT = 200
        val STATUS_VALUES = listOf("todo", "done", "archived", "all")
        private const val DEADLINE_WITH_RECURRENCE =
            "A repeating task can't have its own 'deadline': each occurrence is due recurrence.dueWithinDays days " +
                "after it starts, and 'relevantFrom' sets when the next one starts. Use those instead, or leave " +
                "'recurrence' out for a one-time task."
        private val DATE_PATTERN = Regex("""^\d{4}-\d{2}-\d{2}$""")
    }
}
