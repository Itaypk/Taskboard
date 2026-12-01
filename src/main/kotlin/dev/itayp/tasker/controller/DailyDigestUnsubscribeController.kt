package dev.itayp.tasker.controller

import dev.itayp.tasker.notification.digest.DailyDigestUnsubscribeService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.net.URLEncoder

/**
 * Unsubscribe from the emailed daily digest (#426). Unauthenticated and CSRF-exempt: the token in
 * the query is the credential (`SecurityConfiguration`), and it can only turn the digest off.
 *
 * 204 when the digest is now off (or already was), 404 for an unknown or expired token.
 *
 * The URL is the one in the email's `List-Unsubscribe` header. Mail providers act on it with an
 * RFC 8058 one-click POST; a GET (a client that only opens the link, or a scanner prefetching it)
 * changes nothing and lands on the SPA's confirm page, which POSTs back here.
 */
@RestController
@RequestMapping("/api/digest/unsubscribe")
class DailyDigestUnsubscribeController(
    private val unsubscribeService: DailyDigestUnsubscribeService,
) {

    @PostMapping
    fun unsubscribe(@RequestParam(defaultValue = "") token: String): ResponseEntity<Unit> =
        if (unsubscribeService.unsubscribe(token)) ResponseEntity.noContent().build() else ResponseEntity.notFound().build()

    @GetMapping
    fun confirmPage(@RequestParam(defaultValue = "") token: String): ResponseEntity<Unit> =
        ResponseEntity.status(302)
            .location(URI.create("/digest/unsubscribe?token=" + URLEncoder.encode(token, Charsets.UTF_8)))
            .build()
}
