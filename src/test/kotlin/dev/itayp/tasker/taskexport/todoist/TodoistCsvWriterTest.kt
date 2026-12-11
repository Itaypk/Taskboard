package dev.itayp.tasker.taskexport.todoist

import dev.itayp.tasker.model.RecurrenceKind
import dev.itayp.tasker.model.TaskPriority
import dev.itayp.tasker.model.TaskRecurrence
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.taskexport.ExportWarning
import dev.itayp.tasker.taskexport.ExportWarningCode
import dev.itayp.tasker.taskexport.SimpleEnglishRecurrenceWriter
import dev.itayp.tasker.taskimport.Csv
import dev.itayp.tasker.taskimport.PortableProject
import dev.itayp.tasker.taskimport.PortableTask
import dev.itayp.tasker.taskimport.SimpleEnglishRecurrenceParser
import dev.itayp.tasker.taskimport.todoist.TodoistCsvParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate

class TodoistCsvWriterTest {

    private val writer = TodoistCsvWriter(SimpleEnglishRecurrenceWriter())
    private val parser = TodoistCsvParser(SimpleEnglishRecurrenceParser())

    private val weekly = TaskRecurrence(RecurrenceKind.WEEKLY, day = 5, dueWithinDays = 0)

    private val project = PortableProject(
        name = "Household",
        groups = listOf("Home", "Errands", "Someday"),
        tasks = listOf(
            PortableTask(
                title = "Renew passport", description = "Bring the old one,\n\"and\" a photo", group = "Errands",
                labels = listOf("paperwork", "urgent"), priority = TaskPriority.HIGH,
                deadline = LocalDate.of(2026, 12, 15), estimatedMinutes = 30,
            ),
            PortableTask(title = "Take out the trash", group = "Home", recurrence = weekly, deadline = LocalDate.of(2026, 12, 11)),
            PortableTask(title = "Water plants", group = "Home", priority = TaskPriority.LOW,
                recurrence = TaskRecurrence(RecurrenceKind.EVERY_N_DAYS, every = 3, dueWithinDays = 0)),
            PortableTask(title = "Pay rent", group = "Errands", priority = TaskPriority.MEDIUM,
                recurrence = TaskRecurrence(RecurrenceKind.MONTHLY, day = 31, dueWithinDays = 0)),
            PortableTask(title = "Fix the gate", group = "Home", status = TaskStatus.DONE),
            PortableTask(title = "Old idea", group = "Home", status = TaskStatus.ARCHIVED),
        ),
    )

    private fun rows(project: PortableProject): List<List<String>> =
        Csv.parse(writer.write(project).content.toString(Charsets.UTF_8))

    @Test
    fun `writes sections with their tasks under them, in board order, and skips closed tasks`() {
        val content = rows(project).filter { row -> row.any { it.isNotEmpty() } }.map { it[0] to it[1] }

        assertThat(content).containsExactly(
            "TYPE" to "CONTENT",
            "meta" to "view_style=board",
            "section" to "Home",
            "task" to "Take out the trash",
            "task" to "Water plants",
            "section" to "Errands",
            "task" to "Renew passport @paperwork @urgent",
            "task" to "Pay rent",
            // An empty category is still a section.
            "section" to "Someday",
        )
    }

    @Test
    fun `maps priority, dates, recurrence, estimate and link`() {
        val withUrl = project.copy(tasks = listOf(project.tasks[0].copy(url = "https://example.com/passport")) + project.tasks.drop(1))
        val tasks = rows(withUrl).filter { it[0] == "task" }.associateBy { it[1].substringBefore(" @") }

        val passport = tasks.getValue("Renew passport")
        assertThat(passport[2]).isEqualTo("Bring the old one,\n\"and\" a photo\n\nhttps://example.com/passport")
        assertThat(passport[3]).isEqualTo("1")
        assertThat(passport[4]).isEqualTo("1")
        assertThat(passport.subList(7, 14)).containsExactly("", "", "", "30", "minute", "2026-12-15", "en")

        // A recurring task's deadline comes from its rule, so it isn't written as a one-off deadline.
        val trash = tasks.getValue("Take out the trash")
        assertThat(trash[3]).isEqualTo("4")
        assertThat(trash.subList(7, 14)).containsExactly("every friday", "en", "", "", "", "", "")
        assertThat(tasks.getValue("Pay rent")[7]).isEqualTo("every last day")
    }

    @Test
    fun `round-trips through the Todoist import`() {
        val imported = parser.parse(writer.write(project).content, "Household.csv")

        assertThat(imported.name).isEqualTo("Household")
        val expected = project.tasks.filter { it.status == TaskStatus.TODO }
            // The file groups tasks by category, in category order.
            .sortedBy { project.groups.indexOf(it.group) }
            // The import takes a rule's deadline from the rule.
            .map { if (it.recurrence != null) it.copy(deadline = null) else it }
        assertThat(imported.tasks).containsExactlyElementsOf(expected)
    }

    @Test
    fun `names what Todoist can't hold as it is`() {
        val lossy = PortableProject(
            name = "Lossy",
            tasks = listOf(
                PortableTask(title = "Email @dana about it", labels = listOf("waiting for", "a@b", "ok")),
                PortableTask(title = "Call @sam", labels = listOf("waiting for")),
                PortableTask(title = "Report", recurrence = weekly.copy(dueWithinDays = 2)),
                PortableTask(title = "Stretch", recurrence = weekly.copy(dueWithinDays = null)),
                PortableTask(title = "Done thing", status = TaskStatus.DONE),
            ),
        )

        val file = writer.write(lossy)

        assertThat(file.tasks).isEqualTo(4)
        assertThat(file.warnings).containsExactly(
            ExportWarning(ExportWarningCode.CLOSED_TASKS_LEFT_OUT, 1, listOf("Done thing")),
            ExportWarning(ExportWarningCode.TAGS_RENAMED, 2, listOf("waiting for", "a@b")),
            ExportWarning(ExportWarningCode.TITLE_READ_AS_LABEL, 2, listOf("Email @dana about it", "Call @sam")),
            ExportWarning(ExportWarningCode.RECURRENCE_DUE_DAY_CHANGED, 2, listOf("Report", "Stretch")),
        )
        val contents = rows(lossy).filter { it[0] == "task" }.map { it[1] }
        assertThat(contents.first()).isEqualTo("Email @dana about it @waiting_for @a_b @ok")
    }

    @Test
    fun `warns over Todoist's 300 tasks per file`() {
        val big = PortableProject(name = "Big", tasks = List(301) { PortableTask(title = "Task $it") })

        assertThat(writer.write(big).warnings).containsExactly(ExportWarning(ExportWarningCode.TOO_MANY_TASKS, 301))
    }
}
