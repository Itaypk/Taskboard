package dev.itayp.tasker.external

import dev.itayp.tasker.model.BacklogTask
import dev.itayp.tasker.model.TagColor
import dev.itayp.tasker.model.TaskPriority
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.model.request.CreateBacklogTaskRequest
import dev.itayp.tasker.model.request.RecurrenceInput
import dev.itayp.tasker.model.request.TagInput
import dev.itayp.tasker.model.request.UpdateBacklogTaskRequest
import dev.itayp.tasker.model.request.toInput
import dev.itayp.tasker.model.request.TaskUrl
import dev.itayp.tasker.model.request.validationError
import dev.itayp.tasker.security.TaskerPrincipal
import dev.itayp.tasker.service.BacklogTaskCategoryService
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.BoardMembershipService
import dev.itayp.tasker.service.BoardService
import dev.itayp.tasker.service.TaskEditConflictException
import jakarta.validation.Valid
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * The external task API. Every method is a thin adapter: argument validation and DTO shaping
 * here, all authorization and business rules in the existing services (each of which opens with
 * `BoardMembershipService.requireMember`, so a token cannot reach a board its owner isn't on).
 *
 * Differences from `/api/v1/boards/{boardId}/tasks`, all deliberate:
 * - board id is optional everywhere (defaults to the user's default board / spans all boards on read)
 * - `PATCH` is a genuine partial update; the SPA's `PUT` is a full replace
 * - `complete` and `archive` are single-purpose actions rather than status writes
 * - free-text search via `q`
 * - no hard delete — archive is the reversible equivalent and the right default for a script
 * - single-task responses carry an `ETag` (the task's `version`), and `PATCH` honors `If-Match`
 */
@RestController
@RequestMapping("/api/external/v1/tasks")
class ExternalTaskController(
    private val backlogTaskService: BacklogTaskService,
    private val boardMembershipService: BoardMembershipService,
    private val boardService: BoardService,
    private val categoryService: BacklogTaskCategoryService,
) {

    @GetMapping
    fun listTasks(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @RequestParam(required = false) board: String?,
        @RequestParam(required = false) status: List<String>?,
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) tag: String?,
        @RequestParam(required = false) priority: List<String>?,
        @RequestParam(required = false, defaultValue = "false") includeHidden: Boolean,
        @RequestParam(required = false, defaultValue = "50") limit: Int,
        @RequestParam(required = false, defaultValue = "0") offset: Int,
    ): ResponseEntity<*> {
        val userId = principal.userId

        // Both take a comma-separated list or a repeated parameter; Spring splits either into a list.
        val statusValues = listValues(status)
        statusValues.firstOrNull { it !in STATUS_VALUES }?.let {
            return badRequest("Unknown status '$it'. Allowed: ${STATUS_VALUES.joinToString()} (comma-separated for several).")
        }
        val statusFilter = parseStatusFilter(statusValues)
        val priorityValues = listValues(priority)
        priorityValues.firstOrNull { it !in TaskPriority.allowedValues }?.let {
            return badRequest("Unknown priority '$it'. Allowed: ${TaskPriority.allowedValues.joinToString()} (comma-separated for several).")
        }
        val priorityFilter = priorityValues.mapTo(mutableSetOf()) { TaskPriority.valueOf(it.uppercase()) }
        val effectiveLimit = limit.coerceIn(1, MAX_LIMIT)
        val effectiveOffset = offset.coerceAtLeast(0)

        val boardId = board?.let {
            it.toUuidOrNull() ?: return badRequest("'board' is not a valid id.")
        }

        // Cross-board is the default: a caller asking "what's on my plate" shouldn't have to
        // enumerate boards first. Assistant-hidden tasks stay out unless includeHidden opts in.
        fun fetch(offset: Int, limit: Int?) = backlogTaskService.listTasks(
            userId, boardId,
            statuses = statusFilter.statuses,
            priorities = priorityFilter,
            hideFutureDated = statusFilter.hideFutureDated,
            includeHidden = includeHidden,
            offset = offset,
            limit = limit,
        )

        val page: List<BacklogTask>
        val truncated: Boolean
        if (q.isNullOrBlank() && tag.isNullOrBlank()) {
            // Everything else is a plaintext column, so the database pages and only the page is
            // decrypted. One extra row tells us whether there's more, without a count query.
            val fetched = fetch(effectiveOffset, effectiveLimit + 1)
            page = fetched.take(effectiveLimit)
            truncated = fetched.size > effectiveLimit
        } else {
            // Titles, descriptions and tag labels are encrypted at rest, so these filters can't be
            // pushed into SQL — the same reason the planner's backlog search filters in memory.
            // Bounded by the per-board task limits (#431).
            var tasks = fetch(0, null)
            if (!q.isNullOrBlank()) {
                val needle = q.trim().lowercase()
                tasks = tasks.filter { task ->
                    task.title.lowercase().contains(needle) ||
                        task.description?.lowercase()?.contains(needle) == true
                }
            }
            if (!tag.isNullOrBlank()) {
                val wanted = tag.trim().lowercase()
                tasks = tasks.filter { task -> task.tags.any { it.label.lowercase() == wanted } }
            }
            page = tasks.drop(effectiveOffset).take(effectiveLimit)
            truncated = effectiveOffset + page.size < tasks.size
        }

        val names = boardNames(userId)
        return ResponseEntity.ok(
            ExternalTaskListResponse(
                tasks = page.map { it.toExternalResponse(names[it.boardId] ?: "") },
                count = page.size,
                truncated = truncated,
            )
        )
    }

    /**
     * Like the list, hides assistant-hidden tasks unless `includeHidden=true`, so the flag means the
     * same on every read. The 404 says why, so a caller holding the id (from a plan read with
     * `includeHidden`) knows how to get it.
     */
    @GetMapping("/{id}")
    fun getTask(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @PathVariable id: UUID,
        @RequestParam(required = false, defaultValue = "false") includeHidden: Boolean,
    ): ResponseEntity<*> {
        val task = backlogTaskService.findTask(principal.userId, id)
            ?: return taskNotFound(id)
        if (task.hiddenFromAssistant && !includeHidden) {
            return problem(
                HttpStatus.NOT_FOUND,
                "Task $id is hidden from assistants by the user. Pass includeHidden=true only if the user asked you to work with it.",
            )
        }
        return ok(task, principal.userId)
    }

    @PostMapping
    fun createTask(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @Valid @RequestBody request: ExternalCreateTaskRequest,
    ): ResponseEntity<*> {
        val userId = principal.userId
        val title = request.title?.trim()
        if (title.isNullOrEmpty()) return badRequest("'title' is required and must not be blank.")

        val boardId = if (request.boardId != null) {
            request.boardId.toUuidOrNull() ?: return badRequest("'boardId' is not a valid id.")
        } else {
            // resolveDefaultBoard throws when the user belongs to no board at all.
            runCatching { boardMembershipService.resolveDefaultBoard(userId) }.getOrNull()
                ?: return unprocessable("You have no boards yet. Create one in the app first.")
        }

        // requireMember runs inside the category service, so an unauthorized board id is rejected
        // here before we ever reach createTask.
        val categories = categoryService.getCategories(userId, boardId)
        val categoryId = if (request.categoryId != null) {
            val parsed = request.categoryId.toUuidOrNull()
                ?: return badRequest("'categoryId' is not a valid id.")
            if (categories.none { category -> category.id == parsed }) {
                return unprocessable("Category $parsed does not exist on board $boardId.")
            }
            parsed
        } else {
            // Default to the board's first category so a bare {"title": "..."} call works.
            categories.firstOrNull()?.id
                ?: return unprocessable("Board $boardId has no categories. Create one in the app first.")
        }

        request.priority?.let {
            if (it.lowercase() !in TaskPriority.allowedValues) {
                return badRequest("Unknown priority '$it'. Allowed: ${TaskPriority.allowedValues.joinToString()}.")
            }
        }
        validateDate(request.deadline, "deadline")?.let { return it }
        validateDate(request.relevantFrom, "relevantFrom")?.let { return it }
        validateRecurrence(request.recurrence)?.let { return it }
        validateUrl(request.url)?.let { return it }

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
        return ResponseEntity.status(HttpStatus.CREATED)
            .eTag(eTagOf(created))
            .body(created.toExternalResponse(boardNames(userId)[created.boardId] ?: ""))
    }

    /**
     * Partial update. Reads the task, overlays only what the request actually carries, and hands a
     * complete request to `updateTask` — the same read-merge-write shape
     * `BacklogTaskService.markDone` already uses internally, so the full-replace service contract
     * stays untouched.
     *
     * `If-Match` (optional) makes the write conditional on the version the caller read (#450):
     * a mismatch answers 412 and changes nothing. Without it the merge is still pinned to the version
     * read here, so a change landing between that read and the write answers 409 (safe to retry)
     * instead of being overwritten with the stale values this method merged in.
     */
    @PatchMapping("/{id}")
    fun updateTask(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @PathVariable id: UUID,
        @RequestHeader(name = "If-Match", required = false) ifMatch: String?,
        @Valid @RequestBody request: ExternalUpdateTaskRequest,
    ): ResponseEntity<*> {
        val userId = principal.userId
        // `If-Match: *` only asks that the task exist, which the 404 below covers: same as no header.
        val expectedVersion = ifMatch?.trim()?.takeIf { it != "*" }?.let {
            parseIfMatch(it) ?: return badRequest(
                "If-Match must be a task's ETag as returned by GET, for example \"3\" (or * to skip the check).",
            )
        }
        val current = backlogTaskService.findTask(userId, id) ?: return taskNotFound(id)
        if (expectedVersion != null && expectedVersion != current.version) {
            return staleVersion(id, current.version)
        }

        val clear = request.clear.orEmpty().map { it.trim() }.toSet()
        val unknownClear = clear - ExternalUpdateTaskRequest.CLEARABLE_FIELDS
        if (unknownClear.isNotEmpty()) {
            return badRequest(
                "Cannot clear ${unknownClear.joinToString()}. " +
                    "Clearable fields: ${ExternalUpdateTaskRequest.CLEARABLE_FIELDS.joinToString()}.",
            )
        }

        request.priority?.let {
            if (it.lowercase() !in TaskPriority.allowedValues) {
                return badRequest("Unknown priority '$it'. Allowed: ${TaskPriority.allowedValues.joinToString()}.")
            }
        }
        val newStatus = request.status?.let {
            parseTaskStatus(it) ?: return badRequest(
                "Unknown status '$it'. Allowed: ${TaskStatus.entries.joinToString { s -> s.name.lowercase() }}.",
            )
        } ?: current.status
        validateDate(request.deadline, "deadline")?.let { return it }
        validateDate(request.relevantFrom, "relevantFrom")?.let { return it }
        validateRecurrence(request.recurrence)?.let { return it }
        request.url?.let { validateUrl(it, current.url)?.let { problem -> return problem } }

        val categoryId = if (request.categoryId != null) {
            val parsed = request.categoryId.toUuidOrNull()
                ?: return badRequest("'categoryId' is not a valid id.")
            if (categoryService.getCategories(userId, current.boardId).none { c -> c.id == parsed }) {
                return unprocessable("Category $parsed does not exist on board ${current.boardId}.")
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
            return if (expectedVersion != null) {
                staleVersion(id, latest)
            } else {
                problem(HttpStatus.CONFLICT, "Task $id changed while this update was being applied. Nothing was saved; send the same PATCH again.")
            }
        }
        logger.info("External API updated task {}", id)
        return ok(updated, userId)
    }

    /** Idempotent: completing an already-done task succeeds and returns it unchanged. */
    @PostMapping("/{id}/complete")
    fun completeTask(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @PathVariable id: UUID,
    ): ResponseEntity<*> {
        val task = backlogTaskService.markDone(principal.userId, id)
            ?: return taskNotFound(id)
        logger.info("External API completed task {}", id)
        return ok(task, principal.userId)
    }

    /** The reversible delete. There is no hard-delete on this API by design. */
    @PostMapping("/{id}/archive")
    fun archiveTask(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @PathVariable id: UUID,
    ): ResponseEntity<*> {
        val task = backlogTaskService.archive(principal.userId, id)
            ?: return taskNotFound(id)
        logger.info("External API archived task {}", id)
        return ok(task, principal.userId)
    }

    /** A single task, with its version as a strong `ETag` so a follow-up `PATCH` can send it as `If-Match`. */
    private fun ok(task: BacklogTask, userId: UUID): ResponseEntity<ExternalTaskResponse> =
        ResponseEntity.ok()
            .eTag(eTagOf(task))
            .body(task.toExternalResponse(boardNames(userId)[task.boardId] ?: ""))

    private fun eTagOf(task: BacklogTask): String = "\"${task.version}\""

    /**
     * The task's version from an `If-Match` value: `"3"` (the `ETag` this API sends), or a bare `3`
     * for callers that copied the `version` field. Lists of ETags and weak validators aren't something
     * this API ever hands out, so they're rejected rather than half-supported.
     */
    private fun parseIfMatch(value: String): Long? =
        value.removeSurrounding("\"").toLongOrNull()?.takeIf { it >= 0 }

    private fun staleVersion(id: UUID, currentVersion: Long?): ResponseEntity<ProblemDetail> =
        problem(
            HttpStatus.PRECONDITION_FAILED,
            "Task $id has changed since you read it (now at version ${currentVersion ?: "unknown"}). " +
                "Nothing was saved. GET the task again, check whether your change still applies, and retry " +
                "with the new ETag in If-Match.",
        )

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
     * color for a tag the caller invented. Derived from the label so the same tag name always
     * gets the same color, and so a batch of new tags doesn't come out monochrome. Only used
     * when no tag with that label already exists — `resolveOrCreateTags` matches by label first.
     */
    private fun defaultColorFor(label: String): String {
        val colors = TagColor.entries
        val index = Math.floorMod(label.lowercase().hashCode(), colors.size)
        return colors[index].name.lowercase()
    }

    /** Which statuses a list request asked for, and whether the To Do view's future-dated rule applies. */
    private data class StatusFilter(val statuses: Set<TaskStatus>, val hideFutureDated: Boolean)

    private fun listValues(raw: List<String>?): List<String> =
        raw.orEmpty().map { it.trim().lowercase() }.filter { it.isNotEmpty() }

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

    private fun validateDate(raw: String?, field: String): ResponseEntity<ProblemDetail>? {
        if (raw.isNullOrBlank()) return null
        return if (DATE_PATTERN.matches(raw)) null else badRequest("'$field' must be YYYY-MM-DD.")
    }

    /**
     * Checked here, like [validateRecurrence], so an agent gets an instructional detail rather than
     * the terse message `BacklogTaskService` raises for the SPA. [current] is the stored link: a
     * PATCH may carry an in-app tutorial link back unchanged, which the service accepts.
     */
    private fun validateUrl(url: String?, current: String? = null): ResponseEntity<ProblemDetail>? =
        if (TaskUrl.isAcceptable(url, current)) {
            null
        } else {
            badRequest("'url' must start with http:// or https://, or be omitted.")
        }

    private fun validateRecurrence(input: RecurrenceInput?): ResponseEntity<ProblemDetail>? =
        input?.validationError()?.let {
            badRequest(
                "Invalid 'recurrence': $it Shapes: {kind: EVERY_N_DAYS|EVERY_N_MONTHS, every}, " +
                    "{kind: WEEKLY, day: 1-7}, {kind: MONTHLY, day: 1-31}, {kind: YEARLY, month, day}; " +
                    "optional dueWithinDays 0-365.",
            )
        }

    private fun badRequest(detail: String): ResponseEntity<ProblemDetail> =
        problem(HttpStatus.BAD_REQUEST, detail)

    /**
     * A 404 with a body. `findTask` spans every board the caller belongs to, so "not found" and
     * "not yours" are the same answer here — the detail says so rather than leaving a caller to
     * retry the same id against each board.
     */
    private fun taskNotFound(id: UUID): ResponseEntity<ProblemDetail> =
        problem(HttpStatus.NOT_FOUND, "No task $id on any board you are a member of.")

    private fun unprocessable(detail: String): ResponseEntity<ProblemDetail> =
        problem(HttpStatus.UNPROCESSABLE_CONTENT, detail)

    /**
     * Errors are RFC 7807, matching the rest of the API. The `detail` is written for a model to
     * read: it names what was wrong and what the allowed values are, so an AI caller can correct
     * itself without a human in the loop.
     */
    private fun problem(status: HttpStatus, detail: String): ResponseEntity<ProblemDetail> =
        ResponseEntity.status(status).body(ProblemDetail.forStatusAndDetail(status, detail))

    companion object {
        private val logger = LoggerFactory.getLogger(ExternalTaskController::class.java)
        private const val MAX_LIMIT = 200
        private val STATUS_VALUES = listOf("todo", "done", "archived", "all")
        private val DATE_PATTERN = Regex("""^\d{4}-\d{2}-\d{2}$""")
    }
}
