package dev.itayp.tasker.taskimport

import dev.itayp.tasker.service.BoardMembershipService
import dev.itayp.tasker.service.BoardService
import dev.itayp.tasker.service.UserSettingsService
import org.slf4j.LoggerFactory
import org.springframework.context.MessageSource
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * Imports a file exported from another task app (#404, design #405): picks the format's parser,
 * resolves the target board, and hands the parsed project to [TaskImportWriter].
 *
 * Stateless by design: the summary step and the real import are two uploads of the same file
 * (`confirm=false`, then `true`), so nothing is stored in between. The file itself is never stored
 * or logged; logs carry counts and ids only.
 */
@Service
class TaskImportService(
    parsers: List<TaskImportParser>,
    private val writer: TaskImportWriter,
    private val boardService: BoardService,
    private val boardMembershipService: BoardMembershipService,
    private val userSettingsService: UserSettingsService,
    private val messageSource: MessageSource,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(TaskImportService::class.java)
    private val parsersByFormat = parsers.associateBy { it.format }

    @Transactional
    fun import(userId: UUID, request: TaskImportRequest): TaskImportReport {
        if (request.content.size > MAX_FILE_BYTES) {
            throw TaskImportException(TaskImportErrorCode.FILE_TOO_LARGE, "The file is larger than ${MAX_FILE_BYTES / 1024 / 1024} MB")
        }
        val format = ImportFormat.fromId(request.format)
            ?: throw TaskImportException(
                TaskImportErrorCode.UNSUPPORTED_FORMAT,
                "Unknown format '${request.format}'. Supported: ${ImportFormat.allowedValues.joinToString()}",
            )
        val parser = parsersByFormat[format]
            ?: throw TaskImportException(TaskImportErrorCode.UNSUPPORTED_FORMAT, "Format '${format.id}' has no parser")
        // Resolve the board before reading the file, so a non-member learns nothing from parse errors.
        val existing = request.boardId?.let { boardId ->
            boardMembershipService.requireMember(userId, boardId)
            val name = boardService.listBoardsForUser(userId).first { it.id == boardId }.name
            ImportTarget.ExistingBoard(boardId, name)
        }

        val project = parser.parse(request.content, request.fileName)
        if (project.tasks.isEmpty()) throw TaskImportException(TaskImportErrorCode.NO_TASKS, "The file has no tasks")
        if (project.tasks.size > MAX_TASKS) {
            throw TaskImportException(
                TaskImportErrorCode.TOO_MANY_TASKS,
                "The file has ${project.tasks.size} tasks; one import takes at most $MAX_TASKS",
            )
        }

        val locale = userSettingsService.getLocale(userId)
        val target = existing ?: ImportTarget.NewBoard(newBoardName(request.boardName, project.name, format, locale))
        val plan = writer.plan(userId, project, target, format, request.includeDuplicates, locale)

        val boardId = if (request.confirm) {
            writer.write(userId, plan, todayFor(userId)).also {
                log.info(
                    "Imported {} tasks ({}) into board {}; skipped {} duplicates",
                    plan.tasks.size, format.id, it, plan.duplicates.size,
                )
            }
        } else {
            log.debug("Import summary ({}): {} tasks, {} duplicates", format.id, plan.tasks.size, plan.duplicates.size)
            existing?.boardId
        }
        return TaskImportReport.of(plan, format, imported = request.confirm, boardId = boardId)
    }

    /**
     * The name the user typed, else the source's own (a Todoist project), else "Imported from <app>",
     * cut to the board-name limit rather than refused: a long file name shouldn't fail the import.
     */
    private fun newBoardName(requested: String?, projectName: String?, format: ImportFormat, locale: java.util.Locale): String {
        val name = requested?.trim()?.ifEmpty { null } ?: projectName?.trim()?.ifEmpty { null }
            ?: messageSource.getMessage("taskimport.board.default", arrayOf(format.displayName), locale)
        return name.cutTo(BoardService.MAX_BOARD_NAME_LENGTH).trim()
    }

    private fun todayFor(userId: UUID): LocalDate {
        val zone = runCatching { ZoneId.of(userSettingsService.getOrCreate(userId).timeZone) }.getOrDefault(ZoneId.of("UTC"))
        return LocalDate.ofInstant(clock.instant(), zone)
    }

    companion object {
        const val MAX_FILE_BYTES = 2 * 1024 * 1024
        const val MAX_TASKS = 2000
    }
}

data class TaskImportRequest(
    val content: ByteArray,
    val fileName: String?,
    val format: String,
    /** Null = a new board holding the whole import. */
    val boardId: UUID?,
    /** The new board's name; ignored for an existing board. */
    val boardName: String?,
    val includeDuplicates: Boolean,
    /** False = only summarize; true = write. */
    val confirm: Boolean,
) {
    // ByteArray content makes the generated equals/hashCode meaningless; nothing compares requests.
    override fun equals(other: Any?) = this === other
    override fun hashCode() = System.identityHashCode(this)
}

/**
 * The summary before an import and the report after it: the same shape, so the SPA renders both
 * from one type. Title lists name the user's own tasks back to them, capped at [MAX_LISTED].
 */
data class TaskImportReport(
    val imported: Boolean,
    val format: String,
    val target: TargetKind,
    /** The existing board, or after a confirmed import the new one; null on a new-board summary. */
    val boardId: UUID?,
    val boardName: String,
    val tasks: Int,
    val duplicates: Int,
    val tasksWithLeftovers: Int,
    val truncatedTasks: Int,
    val newCategories: List<String>,
    val newTags: List<String>,
    val duplicateTitles: List<String>,
    val leftoverTitles: List<String>,
    val truncatedTitles: List<String>,
) {
    enum class TargetKind { NEW_BOARD, EXISTING_BOARD }

    companion object {
        const val MAX_LISTED = 50

        fun of(plan: ImportPlan, format: ImportFormat, imported: Boolean, boardId: UUID?): TaskImportReport {
            val withLeftovers = plan.tasks.filter { it.hasLeftovers }
            val truncated = plan.tasks.filter { it.truncated }
            return TaskImportReport(
                imported = imported,
                format = format.id,
                target = if (plan.target is ImportTarget.NewBoard) TargetKind.NEW_BOARD else TargetKind.EXISTING_BOARD,
                boardId = boardId,
                boardName = plan.target.name,
                tasks = plan.tasks.size,
                duplicates = plan.duplicates.size,
                tasksWithLeftovers = withLeftovers.size,
                truncatedTasks = truncated.size,
                newCategories = plan.newCategories,
                newTags = plan.newTags,
                duplicateTitles = plan.duplicates.take(MAX_LISTED).map { it.title },
                leftoverTitles = withLeftovers.take(MAX_LISTED).map { it.title },
                truncatedTitles = truncated.take(MAX_LISTED).map { it.title },
            )
        }
    }
}
