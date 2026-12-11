package dev.itayp.tasker.taskexport

import dev.itayp.tasker.security.TaskerPrincipal
import org.slf4j.LoggerFactory
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Exports a board for another task app (#432). The SPA asks for the summary first, to show what the
 * format can't carry over, then downloads the file from a plain link.
 */
@RestController
@RequestMapping("/api/v1/boards/{boardId}/export")
class TaskExportController(private val exportService: TaskExportService) {
    private val log = LoggerFactory.getLogger(TaskExportController::class.java)

    @GetMapping
    fun download(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @PathVariable boardId: UUID,
        @RequestParam format: String,
    ): ResponseEntity<ByteArray> {
        val export = exportService.export(principal.userId, boardId, format)
        log.info("Board {} exported as {} ({} tasks)", boardId, export.format.id, export.file.tasks)
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(export.format.mediaType))
            .header(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(export.fileName, Charsets.UTF_8).build().toString(),
            )
            .body(export.file.content)
    }

    @GetMapping("/summary")
    fun summary(
        @AuthenticationPrincipal principal: TaskerPrincipal,
        @PathVariable boardId: UUID,
        @RequestParam format: String,
    ): TaskExportSummary {
        val export = exportService.export(principal.userId, boardId, format)
        return TaskExportSummary(
            format = export.format.id,
            fileName = export.fileName,
            tasks = export.file.tasks,
            warnings = export.file.warnings,
        )
    }
}

/** What the download will hold, and what the format can't carry over as it is. */
data class TaskExportSummary(
    val format: String,
    val fileName: String,
    val tasks: Int,
    val warnings: List<ExportWarning>,
)
