package dev.itayp.tasker.taskexport

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class TaskExportServiceTest {

    @Test
    fun `names the file after the board, safe for a file system`() {
        assertThat(TaskExportService.fileName("Household", ExportFormat.TODOIST_CSV)).isEqualTo("Household.csv")
        assertThat(TaskExportService.fileName("Work / Q1: plans?", ExportFormat.TODOIST_CSV)).isEqualTo("Work _ Q1_ plans_.csv")
        assertThat(TaskExportService.fileName("בית", ExportFormat.TODOIST_CSV)).isEqualTo("בית.csv")
        assertThat(TaskExportService.fileName("..", ExportFormat.TODOIST_CSV)).isEqualTo("board.csv")
    }
}
