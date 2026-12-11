package dev.itayp.tasker.taskexport.todoist

import dev.itayp.tasker.model.TaskPriority
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.taskexport.ExportFormat
import dev.itayp.tasker.taskexport.ExportWarning
import dev.itayp.tasker.taskexport.ExportWarningCode
import dev.itayp.tasker.taskexport.ExportedFile
import dev.itayp.tasker.taskexport.RecurrenceTextWriter
import dev.itayp.tasker.taskexport.TaskExportWriter
import dev.itayp.tasker.taskimport.Csv
import dev.itayp.tasker.taskimport.PortableProject
import dev.itayp.tasker.taskimport.PortableTask
import org.springframework.stereotype.Component

/**
 * A board as a Todoist project CSV (#432), the format `TodoistCsvParser` reads (#429). Format
 * reference: https://www.todoist.com/help/articles/import-or-export-a-project-as-a-csv-file-in-todoist-YC8YvN
 *
 * Every category becomes a `section` row with its tasks under it, in board order. Only to-do tasks
 * are written: Todoist's CSV has no completed tasks. Labels can't hold spaces or `@`, so those
 * become `_`, and the import leaves them that way: a one-way trip to Todoist matters more here than
 * a round trip through our own import, which the account export already covers.
 */
@Component
class TodoistCsvWriter(private val recurrenceWriter: RecurrenceTextWriter) : TaskExportWriter {

    override val format = ExportFormat.TODOIST_CSV

    override fun write(project: PortableProject): ExportedFile {
        val open = project.tasks.filter { it.status == TaskStatus.TODO }
        val records = mutableListOf(HEADER, META)
        // Tasks without a category go first, before any section row opens one.
        open.filter { it.group == null }.forEach { records += taskRow(it) }
        val groups = (project.groups + open.mapNotNull { it.group }).distinct()
        for (group in groups) {
            records += BLANK
            records += row(type = "section", content = oneLine(group))
            records += BLANK
            open.filter { it.group == group }.forEach { records += taskRow(it) }
        }
        return ExportedFile(
            content = BOM + Csv.write(records).toByteArray(Charsets.UTF_8),
            tasks = open.size,
            warnings = warnings(project.tasks, open),
        )
    }

    private fun taskRow(task: PortableTask): List<String> {
        val labels = task.labels.map { label(it) }.filter { it.isNotEmpty() }.distinct()
        val recurrence = task.recurrence
        return row(
            type = "task",
            content = (listOf(oneLine(task.title)) + labels.map { "@$it" }).joinToString(" "),
            description = listOfNotNull(task.description?.trim()?.ifEmpty { null }, task.url?.trim()?.ifEmpty { null })
                .joinToString("\n\n"),
            priority = PRIORITY[task.priority] ?: NO_PRIORITY,
            date = recurrence?.let { recurrenceWriter.write(it) }.orEmpty(),
            dateLang = if (recurrence != null) recurrenceWriter.language else "",
            duration = task.estimatedMinutes?.takeIf { it > 0 }?.toString().orEmpty(),
            durationUnit = if (task.estimatedMinutes?.let { it > 0 } == true) "minute" else "",
            // A rule derives its own deadline; Todoist's deadline is a one-off date.
            deadline = task.deadline?.takeIf { recurrence == null }?.toString().orEmpty(),
            deadlineLang = if (task.deadline != null && recurrence == null) "en" else "",
        )
    }

    private fun warnings(all: List<PortableTask>, open: List<PortableTask>): List<ExportWarning> = listOfNotNull(
        ExportWarning.of(ExportWarningCode.CLOSED_TASKS_LEFT_OUT, all.filter { it.status != TaskStatus.TODO }.map { it.title }),
        if (open.size > TODOIST_MAX_TASKS) ExportWarning(ExportWarningCode.TOO_MANY_TASKS, open.size) else null,
        ExportWarning.of(ExportWarningCode.TAGS_RENAMED, open.flatMap { it.labels }.distinct().filter { label(it) != it.trim() }),
        ExportWarning.of(ExportWarningCode.TITLE_READ_AS_LABEL, open.filter { LABEL_IN_TITLE.containsMatchIn(it.title) }.map { it.title }),
        ExportWarning.of(
            ExportWarningCode.RECURRENCE_DUE_DAY_CHANGED,
            open.filter { it.recurrence != null && it.recurrence.dueWithinDays != 0 }.map { it.title },
        ),
    )

    /** A Todoist label: no whitespace and no `@`, which would end it or start another. */
    private fun label(tag: String): String = tag.trim().replace(NOT_IN_LABEL, "_")

    private fun oneLine(text: String): String = text.replace(LINE_BREAKS, " ").trim()

    @Suppress("LongParameterList")
    private fun row(
        type: String,
        content: String,
        description: String = "",
        priority: String = "",
        date: String = "",
        dateLang: String = "",
        duration: String = "",
        durationUnit: String = "",
        deadline: String = "",
        deadlineLang: String = "",
    ): List<String> = listOf(
        type, content, description, priority, if (type == "task") "1" else "",
        // AUTHOR, RESPONSIBLE: Todoist user ids, which we don't have.
        "", "",
        date, dateLang,
        // TIMEZONE: only meaningful for a due time, and we export dates.
        "",
        duration, durationUnit, deadline, deadlineLang,
    )

    private companion object {
        /** Todoist takes at most this many tasks from one file. */
        const val TODOIST_MAX_TASKS = 300
        const val NO_PRIORITY = "4"

        val HEADER = listOf(
            "TYPE", "CONTENT", "DESCRIPTION", "PRIORITY", "INDENT", "AUTHOR", "RESPONSIBLE",
            "DATE", "DATE_LANG", "TIMEZONE", "DURATION", "DURATION_UNIT", "DEADLINE", "DEADLINE_LANG",
        )
        val META = listOf("meta", "view_style=board") + List(HEADER.size - 2) { "" }
        val BLANK = List(HEADER.size) { "" }
        val PRIORITY = mapOf(TaskPriority.HIGH to "1", TaskPriority.MEDIUM to "2", TaskPriority.LOW to "3")
        val BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val NOT_IN_LABEL = Regex("""[\s@]+""")
        val LINE_BREAKS = Regex("""\s*[\r\n]+\s*""")
        /** The same rule `TodoistCsvParser` uses to take labels out of a task's name. */
        val LABEL_IN_TITLE = Regex("""(?<=^|\s)@[^\s@]+""")
    }
}
