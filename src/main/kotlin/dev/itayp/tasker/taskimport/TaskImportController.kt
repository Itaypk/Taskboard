package dev.itayp.tasker.taskimport

import dev.itayp.tasker.security.TaskerPrincipal
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ProblemDetail
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.util.UUID

/**
 * Imports a file exported from another task app (#404). Upload once with `confirm=false` for the
 * summary, then again with `confirm=true` to import; see [TaskImportService].
 *
 * Not under `/boards/{boardId}` because the default target is a board that doesn't exist yet;
 * an existing-board target is checked with the usual membership rule.
 */
@RestController
@RequestMapping("/api/v1/imports")
class TaskImportController(private val importService: TaskImportService) {
    private val log = LoggerFactory.getLogger(TaskImportController::class.java)

    @PostMapping(consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun import(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @RequestPart("file") file: MultipartFile,
        @RequestParam format: String,
        @RequestParam(required = false) boardId: UUID?,
        @RequestParam(required = false) boardName: String?,
        @RequestParam(defaultValue = "false") includeDuplicates: Boolean,
        @RequestParam(defaultValue = "false") confirm: Boolean,
    ): TaskImportReport {
        if (file.size > TaskImportService.MAX_FILE_BYTES) {
            // Checked before reading the bytes; the service checks again for other callers.
            throw TaskImportException(TaskImportErrorCode.FILE_TOO_LARGE, "The file is larger than 2 MB")
        }
        return importService.import(
            principal.userId,
            TaskImportRequest(
                content = file.bytes,
                fileName = file.originalFilename,
                format = format,
                boardId = boardId,
                boardName = boardName,
                includeDuplicates = includeDuplicates,
                confirm = confirm,
            ),
        )
    }

    /** `detail` is English; the SPA keys off `code` for a localized message. */
    @ExceptionHandler(TaskImportException::class)
    fun handleImportException(ex: TaskImportException): ProblemDetail {
        log.info("Task import rejected ({})", ex.code)
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.message ?: "Import failed").apply {
            title = "Import failed"
            setProperty("code", ex.code.name)
        }
    }
}
