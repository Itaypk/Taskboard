package dev.itayp.tasker.taskexport

import dev.itayp.tasker.service.BoardMembershipService
import dev.itayp.tasker.service.BoardService
import dev.itayp.tasker.taskimport.cutTo
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import java.util.UUID

/**
 * Exports one board as a file for another task app (#432): reads the board into the common model
 * and hands it to the format's [TaskExportWriter]. Separate from the account export
 * (`GET /api/v1/account/export`), which stays our own full-fidelity backup format.
 *
 * Read-only, so no usage limits apply. Logs carry counts and ids, never content.
 */
@Service
class TaskExportService(
    writers: List<TaskExportWriter>,
    private val reader: BoardProjectReader,
    private val boardService: BoardService,
    private val boardMembershipService: BoardMembershipService,
) {
    private val log = LoggerFactory.getLogger(TaskExportService::class.java)
    private val writersByFormat = writers.associateBy { it.format }

    @Transactional(readOnly = true)
    fun export(userId: UUID, boardId: UUID, formatId: String): BoardExportFile {
        val format = ExportFormat.fromId(formatId)
            ?: throw ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Unknown format '$formatId'. Supported: ${ExportFormat.allowedValues.joinToString()}",
            )
        val writer = writersByFormat[format]
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Format '${format.id}' has no writer")
        boardMembershipService.requireMember(userId, boardId)
        val boardName = boardService.listBoardsForUser(userId).first { it.id == boardId }.name

        val file = writer.write(reader.read(boardId, boardName))
        log.debug("Exported board {} as {}: {} tasks, {} warnings", boardId, format.id, file.tasks, file.warnings.size)
        return BoardExportFile(fileName(boardName, format), format, file)
    }

    companion object {
        private const val MAX_FILE_NAME_STEM = 100
        private val NOT_IN_FILE_NAME = Regex("""[\\/:*?"<>|\p{Cntrl}]+""")

        /**
         * The board's name, which both Todoist and our own import name the project after, made
         * safe for a file system: path and reserved characters become `_`.
         */
        fun fileName(boardName: String, format: ExportFormat): String {
            val stem = boardName.replace(NOT_IN_FILE_NAME, "_").trim().trim('.').cutTo(MAX_FILE_NAME_STEM).trim()
            return "${stem.ifEmpty { "board" }}.${format.fileExtension}"
        }
    }
}

class BoardExportFile(val fileName: String, val format: ExportFormat, val file: ExportedFile)
