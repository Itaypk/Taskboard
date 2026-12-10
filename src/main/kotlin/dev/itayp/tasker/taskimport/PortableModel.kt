package dev.itayp.tasker.taskimport

import dev.itayp.tasker.model.TaskPriority
import dev.itayp.tasker.model.TaskRecurrence
import dev.itayp.tasker.model.TaskStatus
import java.time.LocalDate

/**
 * The common model of a task file, in both directions: what every import parser produces and
 * [TaskImportWriter] reads, and what `BoardProjectReader` builds from a board for the export
 * writers (`dev.itayp.tasker.taskexport`). On import, values are the source app's, unvalidated and
 * untruncated; the import writer applies our limits.
 */
data class PortableProject(
    /** The source's own name for the whole file (a Todoist project), when it has one. */
    val name: String?,
    val tasks: List<PortableTask>,
    /**
     * Every group in order, including ones no task is in. Set on export, where a board's empty
     * categories are still worth carrying over; import parsers leave it empty and the groups come
     * from the tasks.
     */
    val groups: List<String> = emptyList(),
)

data class PortableTask(
    val title: String,
    val description: String? = null,
    /** The source list or section the task sat in; becomes a category. Null = the fallback category. */
    val group: String? = null,
    /** Source labels; become tags, created when missing. */
    val labels: List<String> = emptyList(),
    val priority: TaskPriority? = null,
    val status: TaskStatus = TaskStatus.TODO,
    val deadline: LocalDate? = null,
    val estimatedMinutes: Int? = null,
    val recurrence: TaskRecurrence? = null,
    /** The task's link. Only http(s) links are stored on import. */
    val url: String? = null,
    /** Sub-tasks and checklist steps, written into the description as a markdown checklist. */
    val checklist: List<PortableChecklistItem> = emptyList(),
    /** Comments on the task, appended to the description. */
    val comments: List<String> = emptyList(),
    /** Source values we have no field for. Appended to the description, and reported. */
    val leftovers: List<LeftoverField> = emptyList(),
)

/** One checklist line. [depth] 0 is directly under the task. */
data class PortableChecklistItem(val text: String, val done: Boolean, val depth: Int = 0)

/** A source value with no field of ours. [kind] picks the localized label it's written under. */
data class LeftoverField(val kind: LeftoverKind, val value: String)

enum class LeftoverKind(val messageKey: String) {
    /** A date we couldn't take as a deadline, or the time of day that a deadline can't hold. */
    DATE("taskimport.leftover.date"),
    /** A recurrence we have no rule for. */
    REPEAT("taskimport.leftover.repeat"),
    ASSIGNEE("taskimport.leftover.assignee"),
    /** A sub-task's own date, priority or assignee, which a checklist line can't hold. */
    SUBTASK("taskimport.leftover.subtask"),
}
