package dev.itayp.tasker.external

import dev.itayp.tasker.ai.access.ReadableBoards
import dev.itayp.tasker.security.TaskerPrincipal
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/** Reference data over HTTP; see [ExternalBoardOperations]. */
@RestController
@RequestMapping("/api/external/v1")
class ExternalBoardController(
    private val operations: ExternalBoardOperations,
) {

    @GetMapping("/me")
    fun me(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        authentication: Authentication,
    ): ResponseEntity<ExternalMeResponse> =
        ResponseEntity.ok(
            operations.me(principal.userId, authentication.authorities.mapNotNullTo(mutableSetOf()) { it.authority }),
        )

    @GetMapping("/boards")
    fun listBoards(
        @AuthenticationPrincipal principal: TaskerPrincipal,
    ): ResponseEntity<List<ExternalBoardResponse>> =
        ResponseEntity.ok(operations.listBoards(principal.userId, ReadableBoards.ALL))

    @GetMapping("/categories")
    fun listCategories(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @RequestParam(required = false) board: String?,
    ): ResponseEntity<List<ExternalCategoryResponse>> =
        ResponseEntity.ok(operations.listCategories(principal.userId, board, ReadableBoards.ALL))

    @GetMapping("/tags")
    fun listTags(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @RequestParam(required = false) board: String?,
    ): ResponseEntity<List<ExternalBoardTagResponse>> =
        ResponseEntity.ok(operations.listTags(principal.userId, board, ReadableBoards.ALL))
}
