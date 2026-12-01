package dev.itayp.tasker.taskimport.todoist

import dev.itayp.tasker.model.TaskPriority
import dev.itayp.tasker.model.TaskRecurrence
import dev.itayp.tasker.taskimport.Csv
import dev.itayp.tasker.taskimport.CsvFormatException
import dev.itayp.tasker.taskimport.ImportFormat
import dev.itayp.tasker.taskimport.ImportedChecklistItem
import dev.itayp.tasker.taskimport.ImportedProject
import dev.itayp.tasker.taskimport.ImportedTask
import dev.itayp.tasker.taskimport.LeftoverField
import dev.itayp.tasker.taskimport.LeftoverKind
import dev.itayp.tasker.taskimport.RecurrenceTextParser
import dev.itayp.tasker.taskimport.TaskImportErrorCode
import dev.itayp.tasker.taskimport.TaskImportException
import dev.itayp.tasker.taskimport.TaskImportParser
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * Todoist's project CSV (one project per file), issue #429. Format reference:
 * https://www.todoist.com/help/articles/import-or-export-a-project-as-a-csv-file-in-todoist-YC8YvN
 *
 * Columns are found by header name, since Todoist adds columns over time. Rows are read in order:
 * a `section` row opens a group for the tasks after it, a `note` row is a comment on the task above,
 * and a task with `INDENT` > 1 is a sub-task of the nearest shallower task, written into its
 * top-level task's checklist. Completed tasks aren't in this export, so every task is to-do.
 */
@Component
class TodoistCsvParser(private val recurrenceParser: RecurrenceTextParser) : TaskImportParser {
    private val log = LoggerFactory.getLogger(TodoistCsvParser::class.java)

    override val format = ImportFormat.TODOIST_CSV

    override fun parse(content: ByteArray, fileName: String?): ImportedProject {
        val builder = ProjectBuilder()
        var rows = 0
        try {
            val records = Csv.records(utf8Reader(content)).iterator()
            if (!records.hasNext()) throw unreadable("The file is empty")
            val header = records.next().map { it.trim().uppercase(Locale.ROOT) }
            REQUIRED_COLUMNS.filter { it !in header }.takeIf { it.isNotEmpty() }?.let {
                throw unreadable("Not a Todoist CSV export: missing column(s) ${it.joinToString()}")
            }
            val index = header.withIndex().associate { (i, name) -> name to i }
            for (record in records) {
                rows++
                val row = Row(record, index)
                when (row["TYPE"].lowercase(Locale.ROOT)) {
                    "section" -> builder.section(row["CONTENT"])
                    "task" -> builder.task(toDraft(row))
                    "note" -> builder.note(row["CONTENT"])
                    // "meta" (view style), blank separator rows, and any future row type.
                    else -> Unit
                }
            }
        } catch (e: CsvFormatException) {
            throw unreadable("Not a valid CSV file: ${e.message}")
        } catch (_: CharacterCodingException) {
            throw unreadable("The file isn't UTF-8 text")
        }
        val project = ImportedProject(name = projectName(fileName), tasks = builder.build())
        log.debug("Parsed Todoist CSV: {} rows, {} top-level tasks", rows, project.tasks.size)
        return project
    }

    private fun toDraft(row: Row): TaskDraft {
        val (title, labels) = splitLabels(row["CONTENT"])
        val leftovers = mutableListOf<LeftoverField>()
        val schedule = readDates(row, leftovers)
        row["RESPONSIBLE"].takeIf { it.isNotBlank() }?.let {
            leftovers += LeftoverField(LeftoverKind.ASSIGNEE, USER_ID_SUFFIX.replace(it, "").trim())
        }
        return TaskDraft(
            title = title,
            description = row["DESCRIPTION"].takeIf { it.isNotBlank() },
            labels = labels,
            priority = when (row["PRIORITY"].trim()) {
                "1" -> TaskPriority.HIGH
                "2" -> TaskPriority.MEDIUM
                "3" -> TaskPriority.LOW
                else -> null
            },
            depth = row["INDENT"].trim().toIntOrNull()?.coerceAtLeast(1) ?: 1,
            schedule = schedule,
            estimatedMinutes = row["DURATION"].trim().toIntOrNull()
                ?.takeIf { it > 0 && row["DURATION_UNIT"].trim().lowercase(Locale.ROOT).let { u -> u.isEmpty() || u == "minute" } },
            leftovers = leftovers,
            rawDetails = listOf(row["DATE"], row["DEADLINE"], USER_ID_SUFFIX.replace(row["RESPONSIBLE"], ""))
                .map { it.trim() }.filter { it.isNotEmpty() },
        )
    }

    /**
     * `DEADLINE` is the deadline. `DATE` (Todoist's "when") becomes the deadline only when there's
     * no `DEADLINE` and it reads as a date; a recurring `DATE` becomes a rule when the recurrence
     * parser maps it. Whatever isn't taken whole is kept as a leftover.
     */
    private fun readDates(row: Row, leftovers: MutableList<LeftoverField>): Schedule {
        val deadline = parseDate(row["DEADLINE"])?.date
        if (deadline == null && row["DEADLINE"].isNotBlank()) {
            leftovers += LeftoverField(LeftoverKind.DATE, row["DEADLINE"].trim())
        }
        val dateText = row["DATE"].trim()
        if (dateText.isEmpty()) return Schedule(deadline, null)

        if (RECURRING.containsMatchIn(dateText.lowercase(Locale.ROOT))) {
            val parsed = recurrenceParser.parse(dateText, row["DATE_LANG"].trim().ifEmpty { null })
            if (parsed == null) {
                leftovers += LeftoverField(LeftoverKind.REPEAT, dateText)
                return Schedule(deadline, null)
            }
            parsed.timeOfDay?.let { leftovers += LeftoverField(LeftoverKind.DATE, dateText) }
            // A rule derives its own deadline; a separate one-off DEADLINE can't sit next to it.
            deadline?.let { leftovers += LeftoverField(LeftoverKind.DATE, row["DEADLINE"].trim()) }
            return Schedule(null, parsed.rule)
        }

        val date = parseDate(dateText)
        if (deadline == null && date != null) {
            if (!date.exact) leftovers += LeftoverField(LeftoverKind.DATE, dateText)
            return Schedule(date.date, null)
        }
        leftovers += LeftoverField(LeftoverKind.DATE, dateText)
        return Schedule(deadline, null)
    }

    /** Labels are `@word` tokens in the task name; they're taken out of the title. */
    private fun splitLabels(content: String): Pair<String, List<String>> {
        val labels = LABEL.findAll(content).map { it.groupValues[1] }.distinct().toList()
        if (labels.isEmpty()) return content.trim() to labels
        val title = LABEL.replace(content, "").replace(WHITESPACE, " ").trim()
        // A task named only by its labels keeps them as its title rather than going blank.
        return (title.ifEmpty { content.trim() }) to labels
    }

    /** Strict UTF-8: a malformed byte fails the read (CharacterCodingException) rather than becoming U+FFFD. */
    private fun utf8Reader(content: ByteArray): Reader = InputStreamReader(
        ByteArrayInputStream(content),
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT),
    )

    /** "Groceries.csv" → "Groceries"; Todoist names an export after its project. */
    private fun projectName(fileName: String?): String? =
        fileName?.substringAfterLast('/')?.substringAfterLast('\\')
            ?.replace(CSV_EXTENSION, "")?.trim()?.takeIf { it.isNotEmpty() }

    private fun unreadable(message: String) = TaskImportException(TaskImportErrorCode.UNREADABLE_FILE, message)

    private class Row(private val fields: List<String>, private val index: Map<String, Int>) {
        operator fun get(column: String): String = index[column]?.let { fields.getOrNull(it) } ?: ""
    }

    private data class Schedule(val deadline: LocalDate?, val recurrence: TaskRecurrence?)

    private data class TaskDraft(
        val title: String,
        val description: String?,
        val labels: List<String>,
        val priority: TaskPriority?,
        val depth: Int,
        val schedule: Schedule,
        val estimatedMinutes: Int?,
        val leftovers: List<LeftoverField>,
        /** The date, deadline and assignee as written, for a sub-task whose checklist line can't hold them. */
        val rawDetails: List<String>,
        val comments: MutableList<String> = mutableListOf(),
    )

    /** Folds the flat, ordered rows into top-level tasks with their sub-tasks as checklists. */
    private class ProjectBuilder {
        private val tasks = mutableListOf<Pair<TaskDraft, String?>>()
        private val subtasks = mutableMapOf<Int, MutableList<Pair<TaskDraft, Int>>>()
        private var section: String? = null
        private var lastDraft: TaskDraft? = null
        private var rootDepth = 1

        fun section(name: String) {
            section = name.trim().ifEmpty { null }
            lastDraft = null
        }

        fun task(draft: TaskDraft) {
            if (draft.title.isBlank()) { lastDraft = null; return }
            val root = tasks.lastIndex
            if (draft.depth > rootDepth && root >= 0) {
                subtasks.getOrPut(root) { mutableListOf() } += draft to (draft.depth - rootDepth - 1)
            } else {
                tasks += draft to section
                rootDepth = draft.depth
            }
            lastDraft = draft
        }

        /** A comment on the task above it; one before any task (a project comment) has nowhere to go. */
        fun note(text: String) {
            text.trim().takeIf { it.isNotEmpty() }?.let { lastDraft?.comments?.add(it) }
        }

        fun build(): List<ImportedTask> = tasks.mapIndexed { i, (draft, group) ->
            val children = subtasks[i].orEmpty()
            ImportedTask(
                title = draft.title,
                description = draft.description,
                group = group,
                labels = (draft.labels + children.flatMap { it.first.labels }).distinct(),
                priority = draft.priority,
                deadline = draft.schedule.deadline,
                estimatedMinutes = draft.estimatedMinutes,
                recurrence = draft.schedule.recurrence,
                checklist = children.map { (child, depth) ->
                    ImportedChecklistItem(child.title, done = false, depth = depth.coerceAtLeast(0))
                },
                comments = draft.comments + children.flatMap { (child, _) ->
                    listOfNotNull(child.description).map { "${child.title}: $it" } +
                        child.comments.map { "${child.title}: $it" }
                },
                leftovers = draft.leftovers + children.flatMap { (child, _) -> subtaskLeftovers(child) },
            )
        }

        /** What a checklist line can't hold: the sub-task's own dates, priority, estimate and assignee. */
        private fun subtaskLeftovers(child: TaskDraft): List<LeftoverField> {
            val details = child.rawDetails +
                listOfNotNull(child.priority?.let { "p${PRIORITY_NUMBER.getValue(it)}" }, child.estimatedMinutes?.let { "$it min" })
            return if (details.isEmpty()) emptyList()
            else listOf(LeftoverField(LeftoverKind.SUBTASK, "${child.title}: ${details.joinToString(", ")}"))
        }
    }

    private data class ParsedDate(val date: LocalDate, val exact: Boolean)

    /**
     * Exports have used ISO dates; the hand-written form ("Mar 31 2025", "31 Mar 2025") is accepted
     * too. A trailing time keeps the date but marks it inexact, so the caller keeps the text.
     */
    private fun parseDate(raw: String): ParsedDate? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        ISO_DATE_PREFIX.find(text)?.let { m ->
            val date = runCatching { LocalDate.parse(m.value) }.getOrNull() ?: return null
            return ParsedDate(date, exact = m.value.length == text.length)
        }
        val (datePart, hasTime) = TIME_TAIL.find(text)?.let { text.substring(0, it.range.first).trim() to true }
            ?: (text to false)
        for (formatter in TEXT_DATE_FORMATS) {
            try {
                return ParsedDate(LocalDate.parse(datePart.replace(",", ""), formatter), exact = !hasTime)
            } catch (_: DateTimeParseException) {
                // try the next shape
            }
        }
        return null
    }

    private companion object {
        val REQUIRED_COLUMNS = listOf("TYPE", "CONTENT")
        val LABEL = Regex("""(?<=^|\s)@([^\s@]+)""")
        val WHITESPACE = Regex("\\s+")
        val USER_ID_SUFFIX = Regex("""\s*\(\d+\)\s*$""")
        val CSV_EXTENSION = Regex("""\.csv$""", RegexOption.IGNORE_CASE)
        val RECURRING = Regex("""^every!?\s|^(daily|weekly|monthly|yearly|annually)\b""")
        val ISO_DATE_PREFIX = Regex("""^\d{4}-\d{2}-\d{2}""")
        val TIME_TAIL = Regex("""\s+(?:at\s+|@\s*)?\d{1,2}:\d{2}(?:\s*[ap]m)?$""", RegexOption.IGNORE_CASE)
        val PRIORITY_NUMBER = mapOf(TaskPriority.HIGH to 1, TaskPriority.MEDIUM to 2, TaskPriority.LOW to 3)
        val TEXT_DATE_FORMATS: List<DateTimeFormatter> = listOf("MMM d yyyy", "d MMM yyyy", "MMMM d yyyy", "d MMMM yyyy")
            .map { DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(it).toFormatter(Locale.ENGLISH) }
    }
}
