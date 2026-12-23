package dev.itayp.tasker.controller

import dev.itayp.tasker.model.request.TaskSearchRequest
import dev.itayp.tasker.model.response.TaskSearchHit
import dev.itayp.tasker.model.response.TaskSearchResponse
import dev.itayp.tasker.model.response.toSearchHit
import dev.itayp.tasker.security.TaskerPrincipal
import dev.itayp.tasker.service.TaskSearchService
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** Search over every board the user is on (#236), so unlike the task CRUD it isn't board-scoped. */
@RestController
@RequestMapping("/api/v1/task-search")
class TaskSearchController(
    private val taskSearchService: TaskSearchService,
) {

    /** A POST so that what people search for stays out of URLs, and with them out of access logs. */
    @PostMapping
    fun search(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @Valid @RequestBody request: TaskSearchRequest,
    ): ResponseEntity<TaskSearchResponse> {
        val result = taskSearchService.search(principal.userId, request.query)
        return ResponseEntity.ok(TaskSearchResponse(result.tasks.map { it.toSearchHit() }, result.truncated))
    }

    @GetMapping("/recent")
    fun recentlyDone(@AuthenticationPrincipal principal: TaskerPrincipal): ResponseEntity<List<TaskSearchHit>> =
        ResponseEntity.ok(taskSearchService.recentlyDone(principal.userId).map { it.toSearchHit() })
}
