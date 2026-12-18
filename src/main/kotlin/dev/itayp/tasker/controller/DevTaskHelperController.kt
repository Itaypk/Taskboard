package dev.itayp.tasker.controller

import dev.itayp.tasker.planning.DevTaskHelperFixtures
import dev.itayp.tasker.planning.DevTaskHelperStatus
import dev.itayp.tasker.planning.StuckSignal
import dev.itayp.tasker.planning.StuckTaskHelper
import dev.itayp.tasker.security.TaskerPrincipal
import org.springframework.context.annotation.Profile
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Test fixtures for the stuck-task helper (#232), used by the "Stuck-task helper" panel of
 * `dev-planning.html`. Seed a task's counters here, then start a session there: the helper asks
 * after the capacity question, through the real [dev.itayp.tasker.planning.WeeklyPlanningOrchestrator].
 */
@RestController
@RequestMapping("/api/dev/planning/helper")
@Profile("dev")
class DevTaskHelperController(
    private val fixtures: DevTaskHelperFixtures,
) {

    @GetMapping
    fun status(@AuthenticationPrincipal principal: TaskerPrincipal): DevTaskHelperStatus =
        fixtures.status(principal.userId)

    @PostMapping("/stuck")
    fun makeStuck(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @RequestBody request: DevMakeStuckRequest,
    ): ResponseEntity<DevTaskHelperStatus> {
        if (request.count < 0) return ResponseEntity.badRequest().build()
        fixtures.makeStuck(principal.userId, request.taskId, request.signal, request.count)
        return ResponseEntity.ok(fixtures.status(principal.userId))
    }

    @PostMapping("/reset")
    fun reset(@AuthenticationPrincipal principal: TaskerPrincipal): DevTaskHelperStatus {
        fixtures.reset(principal.userId)
        return fixtures.status(principal.userId)
    }
}

data class DevMakeStuckRequest(
    val taskId: UUID,
    val signal: StuckSignal,
    val count: Int = StuckTaskHelper.THRESHOLD,
)
