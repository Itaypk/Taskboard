package dev.itayp.tasker.external

import dev.itayp.tasker.ai.access.ReadableBoards
import dev.itayp.tasker.security.TaskerPrincipal
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Weekly plans over HTTP; see [ExternalPlanOperations]. The `plan` scope these need is enforced on
 * the filter chain.
 */
@RestController
@RequestMapping("/api/external/v1")
class ExternalPlanController(
    private val operations: ExternalPlanOperations,
) {

    /** A week's plan and events. 200 with `plan: null` for a week that was never planned. */
    @GetMapping("/plans/week/{week}")
    fun getWeek(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @PathVariable week: String,
        @RequestParam(required = false, defaultValue = "false") includeHidden: Boolean,
    ): ResponseEntity<ExternalWeekPlanResponse> =
        ResponseEntity.ok(operations.getWeek(principal.userId, week, includeHidden, ReadableBoards.ALL))

    /**
     * Replaces the week's plan with the submitted one. 201 when it is the week's first plan, 200 when
     * it revises an existing one. The body is the week as it now stands, the same shape as the GET.
     */
    @PutMapping("/plans/week/{week}")
    fun submitPlan(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @PathVariable week: String,
        @RequestParam(required = false, defaultValue = "false") includeHidden: Boolean,
        @RequestBody request: ExternalSubmitPlanRequest,
    ): ResponseEntity<ExternalWeekPlanResponse> {
        val submitted = operations.submitPlan(principal.userId, week, includeHidden, request, ReadableBoards.ALL)
        return ResponseEntity.status(if (submitted.created) HttpStatus.CREATED else HttpStatus.OK).body(submitted.week)
    }

    /** Cancels a one-off event before it starts. Cancelling an already-cancelled event succeeds (204). */
    @PostMapping("/events/{eventId}/cancel")
    fun cancelEvent(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @PathVariable eventId: UUID,
    ): ResponseEntity<Void> {
        operations.cancelEvent(principal.userId, eventId)
        return ResponseEntity.noContent().build()
    }
}
