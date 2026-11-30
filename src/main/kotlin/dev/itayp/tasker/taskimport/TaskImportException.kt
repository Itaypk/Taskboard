package dev.itayp.tasker.taskimport

/** Stable codes the SPA maps to localized messages. */
enum class TaskImportErrorCode {
    UNSUPPORTED_FORMAT,
    FILE_TOO_LARGE,
    /** Not a file in the chosen format: wrong columns, broken quoting, not UTF-8 text. */
    UNREADABLE_FILE,
    /** The file parsed but holds no tasks. */
    NO_TASKS,
    TOO_MANY_TASKS,
}

/** A rejected import. [message] is English and names no file content. Maps to 400. */
class TaskImportException(val code: TaskImportErrorCode, message: String) : RuntimeException(message)
