package dev.itayp.tasker.taskimport.todoist

import dev.itayp.tasker.model.RecurrenceKind
import dev.itayp.tasker.model.TaskPriority
import dev.itayp.tasker.model.TaskRecurrence
import dev.itayp.tasker.taskimport.ImportedChecklistItem
import dev.itayp.tasker.taskimport.LeftoverField
import dev.itayp.tasker.taskimport.LeftoverKind
import dev.itayp.tasker.taskimport.SimpleEnglishRecurrenceParser
import dev.itayp.tasker.taskimport.TaskImportErrorCode
import dev.itayp.tasker.taskimport.TaskImportException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.LocalDate

class TodoistCsvParserTest {

    private val parser = TodoistCsvParser(SimpleEnglishRecurrenceParser())

    private fun fixture(): ByteArray = javaClass.getResourceAsStream("/taskimport/todoist-project.csv")!!.readAllBytes()

    private val project by lazy { parser.parse(fixture(), "Household.csv") }

    @Test
    fun `names the project after the file and keeps top-level tasks in order`() {
        assertThat(project.name).isEqualTo("Household")
        assertThat(project.tasks.map { it.title })
            .containsExactly("Renew passport", "Household chores", "Water plants", "Call the bank", "Book dentist")
    }

    @Test
    fun `maps labels, priority, dates, estimate and comments`() {
        val task = project.tasks[0]

        assertThat(task.group).isNull()
        assertThat(task.labels).containsExactly("errands")
        assertThat(task.description).isEqualTo("Bring the old one")
        assertThat(task.priority).isEqualTo(TaskPriority.HIGH)
        assertThat(task.deadline).isEqualTo(LocalDate.of(2026, 12, 15))
        assertThat(task.estimatedMinutes).isEqualTo(30)
        assertThat(task.comments).containsExactly("Office opens at 9")
        assertThat(task.leftovers).isEmpty()
    }

    @Test
    fun `folds sub-tasks into a checklist and keeps what a checklist line can't hold`() {
        val task = project.tasks[1]

        assertThat(task.group).isEqualTo("Home")
        assertThat(task.priority).isNull()
        assertThat(task.deadline).isEqualTo(LocalDate.of(2026, 12, 20))
        assertThat(task.checklist).containsExactly(
            ImportedChecklistItem("Clean the kitchen", done = false, depth = 0),
            ImportedChecklistItem("Wipe the oven", done = false, depth = 1),
            ImportedChecklistItem("Take out the trash", done = false, depth = 0),
        )
        assertThat(task.leftovers).containsExactly(
            LeftoverField(LeftoverKind.SUBTASK, "Clean the kitchen: every friday, Sam"),
            LeftoverField(LeftoverKind.SUBTASK, "Take out the trash: p3"),
        )
    }

    @Test
    fun `maps a recurrence it knows and keeps its time of day`() {
        val task = project.tasks[2]

        assertThat(task.labels).containsExactly("home", "garden")
        assertThat(task.description).isEqualTo("Line one\n\"quoted\", line two")
        assertThat(task.recurrence).isEqualTo(TaskRecurrence(RecurrenceKind.EVERY_N_DAYS, every = 3, dueWithinDays = 0))
        assertThat(task.leftovers).containsExactly(LeftoverField(LeftoverKind.DATE, "every 3 days at 8:00"))
    }

    @Test
    fun `keeps a recurrence it can't map as text`() {
        val task = project.tasks[3]

        assertThat(task.recurrence).isNull()
        assertThat(task.leftovers).containsExactly(LeftoverField(LeftoverKind.REPEAT, "every 2nd monday"))
    }

    @Test
    fun `prefers DEADLINE and keeps a DATE next to it`() {
        val task = project.tasks[4]

        assertThat(task.deadline).isEqualTo(LocalDate.of(2026, 12, 31))
        assertThat(task.leftovers).containsExactly(LeftoverField(LeftoverKind.DATE, "Dec 3 2026 at 10:00"))
    }

    @Test
    fun `takes a plain DATE as the deadline when there is no DEADLINE`() {
        val csv = "TYPE,CONTENT,DATE\ntask,A,Mar 31 2027\ntask,B,2027-04-01 10:00\n"

        val tasks = parser.parse(csv.toByteArray(), null).tasks

        assertThat(tasks.map { it.deadline }).containsExactly(LocalDate.of(2027, 3, 31), LocalDate.of(2027, 4, 1))
        assertThat(tasks[0].leftovers).isEmpty()
        assertThat(tasks[1].leftovers).containsExactly(LeftoverField(LeftoverKind.DATE, "2027-04-01 10:00"))
    }

    @Test
    fun `rejects a file without Todoist's columns`() {
        assertThatThrownBy { parser.parse("name,due\nA,today\n".toByteArray(), "x.csv") }
            .isInstanceOfSatisfying(TaskImportException::class.java) {
                assertThat(it.code).isEqualTo(TaskImportErrorCode.UNREADABLE_FILE)
            }
    }

    @Test
    fun `rejects a file that isn't UTF-8`() {
        val latin1 = "TYPE,CONTENT\ntask,Café\n".toByteArray(Charsets.ISO_8859_1)

        assertThatThrownBy { parser.parse(latin1, "x.csv") }
            .isInstanceOfSatisfying(TaskImportException::class.java) {
                assertThat(it.code).isEqualTo(TaskImportErrorCode.UNREADABLE_FILE)
            }
    }
}
