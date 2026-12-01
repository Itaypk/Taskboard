package dev.itayp.tasker.taskimport

import dev.itayp.tasker.model.RecurrenceKind
import dev.itayp.tasker.model.TaskRecurrence
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

class SimpleEnglishRecurrenceParserTest {

    private val parser = SimpleEnglishRecurrenceParser()

    @ParameterizedTest
    @CsvSource(
        "every day, EVERY_N_DAYS, 1, , ",
        "Daily, EVERY_N_DAYS, 1, , ",
        "every! 3 days, EVERY_N_DAYS, 3, , ",
        "every other day, EVERY_N_DAYS, 2, , ",
        "every week, EVERY_N_DAYS, 7, , ",
        "every 2 weeks, EVERY_N_DAYS, 14, , ",
        "every month, EVERY_N_MONTHS, 1, , ",
        "every 6 months, EVERY_N_MONTHS, 6, , ",
        "every year, EVERY_N_MONTHS, 12, , ",
        "every friday, WEEKLY, , 5, ",
        "every Mon, WEEKLY, , 1, ",
        "every 15th, MONTHLY, , 15, ",
        "every month on the 1st, MONTHLY, , 1, ",
        "every last day, MONTHLY, , 31, ",
        "every jan 31, YEARLY, , 31, 1",
        "every 4th of july, YEARLY, , 4, 7",
    )
    fun `maps the supported phrasings`(text: String, kind: RecurrenceKind, every: Int?, day: Int?, month: Int?) {
        val parsed = parser.parse(text, "en")

        assertThat(parsed?.rule).isEqualTo(TaskRecurrence(kind, every = every, day = day, month = month, dueWithinDays = 0))
        assertThat(parsed?.timeOfDay).isNull()
    }

    @ParameterizedTest
    @ValueSource(strings = ["every month @ 13:00", "every day at 9am", "every friday at 17:30"])
    fun `keeps the time of day it drops`(text: String) {
        assertThat(parser.parse(text, "en")?.timeOfDay).isNotNull()
    }

    @ParameterizedTest
    @ValueSource(strings = ["every weekday", "every mon, fri", "every 2nd monday", "every day starting jan 3", "every feb 30", "tomorrow", ""])
    fun `returns null for anything else`(text: String) {
        assertThat(parser.parse(text, "en")).isNull()
    }

    @ParameterizedTest
    @ValueSource(strings = ["de", "pt_BR"])
    fun `returns null for other languages`(language: String) {
        assertThat(parser.parse("every day", language)).isNull()
    }
}
