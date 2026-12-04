package dev.itayp.tasker.controller

import dev.itayp.tasker.model.response.ContentPageResponse
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.security.MessageDigest
import java.util.HexFormat

/**
 * Public, unauthenticated: a [ContentPage]'s body, rendered by [ContentPageRenderer]. The SPA fetches
 * it when the visitor navigates to the page inside the app; a direct load already carries the same
 * markup in the document ([IndexHtmlController]). Keeping the markdown out of the bundle means the two
 * can't drift, and the page needs no markdown library in the browser.
 */
@RestController
class ContentPageController(private val renderer: ContentPageRenderer, private val contentPages: ContentPages) {

    private val responses: Map<ContentPage, Pair<ContentPageResponse, String>> by lazy {
        contentPages.shown.mapNotNull { page ->
            renderer.body(page)?.let { html -> page to (ContentPageResponse(html) to etagOf(html)) }
        }.toMap()
    }

    @GetMapping("/api/public/content/{slug}")
    fun content(@PathVariable slug: String): ResponseEntity<ContentPageResponse> {
        val (body, etag) = ContentPage.forSlug(slug)?.let { responses[it] }
            ?: return ResponseEntity.notFound().build()
        // A repeat visit revalidates and gets a 304 (Spring compares If-None-Match for a GET).
        return ResponseEntity.ok().eTag(etag).body(body)
    }

    private fun etagOf(html: String): String =
        "\"" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(html.toByteArray())).take(32) + "\""
}
