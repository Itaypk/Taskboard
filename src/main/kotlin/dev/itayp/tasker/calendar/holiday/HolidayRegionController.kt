package dev.itayp.tasker.calendar.holiday

import dev.itayp.tasker.security.TaskerPrincipal
import jakarta.validation.Valid
import jakarta.validation.constraints.Size
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class UpdateHolidayRegionsRequest(
    @field:Size(max = 10) val regions: List<String>, // each must be in the catalog, which the service checks
)

/**
 * Settings › Calendar: the public holiday regions the planner reads (GitHub issue #413). Saved on
 * its own, like the rest of the calendar card. 404 when the instance has the feature off.
 */
@RestController
@RequestMapping("/api/v1/holiday-regions")
class HolidayRegionController(private val service: HolidayCalendarService) {

    @GetMapping
    fun get(@AuthenticationPrincipal principal: TaskerPrincipal): HolidayRegionsView = service.view(principal.userId)

    @PutMapping
    fun update(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @Valid @RequestBody request: UpdateHolidayRegionsRequest,
    ): HolidayRegionsView = service.update(principal.userId, request.regions)
}
