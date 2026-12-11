package dev.itayp.tasker.taskexport

import dev.itayp.tasker.taskimport.PortableProject

/**
 * Turns a board, read into the common [PortableProject], into one file in another app's format
 * (#432). The export twin of `TaskImportParser`: adding an export format means adding one of these
 * as a Spring bean and an [ExportFormat] value; nothing else changes.
 *
 * Writers are pure (no database, no clock) and must never log content.
 */
interface TaskExportWriter {
    val format: ExportFormat

    fun write(project: PortableProject): ExportedFile
}

/** Supported export formats. [id] is the API value; [displayName] is how the dialog names the target app. */
enum class ExportFormat(val id: String, val displayName: String, val mediaType: String, val fileExtension: String) {
    TODOIST_CSV("todoist-csv", "Todoist", "text/csv;charset=UTF-8", "csv");

    companion object {
        val allowedValues: List<String> = entries.map { it.id }

        fun fromId(raw: String): ExportFormat? = entries.find { it.id.equals(raw.trim(), ignoreCase = true) }
    }
}

/** The file's bytes, and what the format couldn't carry over as it is. */
class ExportedFile(
    val content: ByteArray,
    /** How many tasks the file holds. */
    val tasks: Int,
    val warnings: List<ExportWarning>,
)

/**
 * Something the target format loses or changes. [examples] are task titles or tag labels the user
 * can look for, capped at [MAX_EXAMPLES]; [count] is the full number.
 */
data class ExportWarning(val code: ExportWarningCode, val count: Int, val examples: List<String> = emptyList()) {
    companion object {
        const val MAX_EXAMPLES = 20

        fun of(code: ExportWarningCode, items: List<String>): ExportWarning? =
            if (items.isEmpty()) null else ExportWarning(code, items.size, items.distinct().take(MAX_EXAMPLES))
    }
}

/** Format-independent codes; the SPA keys a localized sentence off each. */
enum class ExportWarningCode {
    /** Done and archived tasks the format has no place for. */
    CLOSED_TASKS_LEFT_OUT,
    /** More tasks than the target app takes from one file. */
    TOO_MANY_TASKS,
    /** Tag labels the target app can't hold as they are (written with a stand-in character). */
    TAGS_RENAMED,
    /** Titles the target app would read part of as something else (Todoist: `@word` becomes a label). */
    TITLE_READ_AS_LABEL,
    /** Recurring tasks whose deadline isn't the occurrence day; written as due on the day. */
    RECURRENCE_DUE_DAY_CHANGED,
}
