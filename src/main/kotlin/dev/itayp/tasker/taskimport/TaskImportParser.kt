package dev.itayp.tasker.taskimport

/**
 * Turns one exported file into the common [ImportedProject]. Adding an import format means adding
 * one of these as a Spring bean; nothing else changes.
 *
 * Parsers must be deterministic and must never log file content (titles, descriptions, comments).
 * A file that isn't in the format throws [TaskImportException] with [TaskImportErrorCode.UNREADABLE_FILE].
 */
interface TaskImportParser {
    val format: ImportFormat

    fun parse(content: ByteArray, fileName: String?): ImportedProject
}

/** Supported import formats. [id] is the API value; [displayName] is how the report names the source. */
enum class ImportFormat(val id: String, val displayName: String) {
    TODOIST_CSV("todoist-csv", "Todoist");

    companion object {
        val allowedValues: List<String> = entries.map { it.id }

        fun fromId(raw: String): ImportFormat? = entries.find { it.id.equals(raw.trim(), ignoreCase = true) }
    }
}
