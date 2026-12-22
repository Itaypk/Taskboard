package dev.itayp.tasker.controller

import dev.itayp.tasker.security.TaskerPrincipal
import dev.itayp.tasker.service.UserSettingsService
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController

/** A signed-in user opened the "What's new" page, so its menu item loses the dot, on every device. */
@RestController
class WhatsNewController(private val userSettingsService: UserSettingsService) {

    @PostMapping("/api/v1/whats-new/seen")
    fun markSeen(@AuthenticationPrincipal principal: TaskerPrincipal): ResponseEntity<Unit> {
        userSettingsService.markWhatsNewSeen(principal.userId)
        return ResponseEntity.noContent().build()
    }
}
