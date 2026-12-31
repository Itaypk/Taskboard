package dev.itayp.tasker.external

import org.springframework.http.HttpStatus
import java.util.UUID

/**
 * A request the external operations refuse, with a [detail] written for a model to read: what was
 * wrong and what the allowed values are. The REST controllers answer it as RFC 7807
 * ([ExternalApiExceptionHandler]); other surfaces over the same operations render it their own way.
 *
 * [status] is the REST status, kept here because it is also the clearest name for the kind of
 * failure (400 malformed, 404 unknown, 409 retry, 422 valid but impossible).
 *
 * An expected outcome rather than a fault, so no stack trace is captured.
 */
open class ExternalApiProblem(val status: HttpStatus, val detail: String) :
    RuntimeException(detail, null, false, false)

/**
 * A conditional task write whose expected version is no longer current. Separate from a plain
 * [ExternalApiProblem] because the remedy names the surface's own mechanism (REST's `If-Match`
 * header), so each surface words the detail itself.
 */
class StaleTaskVersionException(val taskId: UUID, val currentVersion: Long?) :
    ExternalApiProblem(
        HttpStatus.PRECONDITION_FAILED,
        "Task $taskId has changed since you read it (now at version ${currentVersion ?: "unknown"}). Nothing was saved.",
    )

/** What a caller hears about a board left out of its [dev.itayp.tasker.ai.access.ReadableBoards]. */
internal const val AI_OFF_ON_BOARD =
    "a board whose owner has turned off connected assistants, so assistants can't see its contents. Tell the user."

internal fun badRequest(detail: String): Nothing = throw ExternalApiProblem(HttpStatus.BAD_REQUEST, detail)

internal fun notFound(detail: String): Nothing = throw ExternalApiProblem(HttpStatus.NOT_FOUND, detail)

internal fun conflict(detail: String): Nothing = throw ExternalApiProblem(HttpStatus.CONFLICT, detail)

internal fun unprocessable(detail: String): Nothing = throw ExternalApiProblem(HttpStatus.UNPROCESSABLE_CONTENT, detail)
