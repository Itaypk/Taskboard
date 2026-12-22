package dev.itayp.tasker.external

import dev.itayp.tasker.ai.access.ReadableBoards
import dev.itayp.tasker.security.TaskerPrincipal
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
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
 * The external task API over HTTP. The rules live in [ExternalTaskOperations]; this class maps
 * request parameters onto them and adds what only HTTP has: status codes, and the task's version
 * as a strong `ETag` that `PATCH` accepts back as `If-Match`. Refusals become RFC 7807 in
 * [ExternalApiExceptionHandler].
 */
@RestController
@RequestMapping("/api/external/v1/tasks")
class ExternalTaskController(
    private val operations: ExternalTaskOperations,
) {

    @GetMapping
    fun listTasks(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @RequestParam(required = false) board: String?,
        // Both take a comma-separated list or a repeated parameter; Spring splits either into a list.
        @RequestParam(required = false) status: List<String>?,
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) tag: String?,
        @RequestParam(required = false) priority: List<String>?,
        @RequestParam(required = false, defaultValue = "false") includeHidden: Boolean,
        @RequestParam(required = false, defaultValue = "${ExternalTaskOperations.DEFAULT_LIMIT}") limit: Int,
        @RequestParam(required = false, defaultValue = "0") offset: Int,
    ): ResponseEntity<ExternalTaskListResponse> =
        ResponseEntity.ok(
            operations.listTasks(
                principal.userId,
                ExternalTaskOperations.TaskQuery(
                    board = board,
                    statuses = status.orEmpty(),
                    q = q,
                    tag = tag,
                    priorities = priority.orEmpty(),
                    includeHidden = includeHidden,
                    limit = limit,
                    offset = offset,
                ),
                ReadableBoards.ALL,
            ),
        )

    @GetMapping("/{id}")
    fun getTask(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @PathVariable id: UUID,
        @RequestParam(required = false, defaultValue = "false") includeHidden: Boolean,
    ): ResponseEntity<ExternalTaskResponse> =
        ok(operations.getTask(principal.userId, id, includeHidden, ReadableBoards.ALL))

    @PostMapping
    fun createTask(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @Valid @RequestBody request: ExternalCreateTaskRequest,
    ): ResponseEntity<ExternalTaskResponse> {
        val created = operations.createTask(principal.userId, request, ReadableBoards.ALL)
        return ResponseEntity.status(HttpStatus.CREATED).eTag(eTagOf(created)).body(created)
    }

    /**
     * Partial update (see [ExternalTaskOperations.updateTask]). `If-Match` (optional) makes it
     * conditional on the version the caller read: a mismatch is a 412 and saves nothing.
     */
    @PatchMapping("/{id}")
    fun updateTask(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @PathVariable id: UUID,
        @RequestHeader(name = "If-Match", required = false) ifMatch: String?,
        @Valid @RequestBody request: ExternalUpdateTaskRequest,
    ): ResponseEntity<ExternalTaskResponse> {
        // `If-Match: *` only asks that the task exist, which the 404 covers: same as no header.
        val expectedVersion = ifMatch?.trim()?.takeIf { it != "*" }?.let {
            parseIfMatch(it) ?: badRequest(
                "If-Match must be a task's ETag as returned by GET, for example \"3\" (or * to skip the check).",
            )
        }
        return ok(operations.updateTask(principal.userId, id, expectedVersion, request, ReadableBoards.ALL))
    }

    /** Idempotent: completing an already-done task succeeds and returns it unchanged. */
    @PostMapping("/{id}/complete")
    fun completeTask(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @PathVariable id: UUID,
    ): ResponseEntity<ExternalTaskResponse> =
        ok(operations.completeTask(principal.userId, id, ReadableBoards.ALL))

    /** The reversible delete. There is no hard delete on this API by design. */
    @PostMapping("/{id}/archive")
    fun archiveTask(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @PathVariable id: UUID,
    ): ResponseEntity<ExternalTaskResponse> =
        ok(operations.archiveTask(principal.userId, id, ReadableBoards.ALL))

    /** A single task, with its version as a strong `ETag` so a follow-up `PATCH` can send it as `If-Match`. */
    private fun ok(task: ExternalTaskResponse): ResponseEntity<ExternalTaskResponse> =
        ResponseEntity.ok().eTag(eTagOf(task)).body(task)

    private fun eTagOf(task: ExternalTaskResponse): String = "\"${task.version}\""

    /**
     * The task's version from an `If-Match` value: `"3"` (the `ETag` this API sends), or a bare `3`
     * for callers that copied the `version` field. Lists of ETags and weak validators aren't something
     * this API ever hands out, so they're rejected rather than half-supported.
     */
    private fun parseIfMatch(value: String): Long? =
        value.removeSurrounding("\"").toLongOrNull()?.takeIf { it >= 0 }
}
