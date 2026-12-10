package dev.itayp.tasker.taskexport

import dev.itayp.tasker.model.RecurrenceKind
import dev.itayp.tasker.model.TaskRecurrence
import dev.itayp.tasker.taskimport.SimpleEnglishRecurrenceParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class SimpleEnglishRecurrenceWriterTest {

    private val writer = SimpleEnglishRecurrenceWriter()
    private val parser = SimpleEnglishRecurrenceParser()

    @ParameterizedTest(name = "{1}")
    @MethodSource("rules")
    fun `writes text the import parser reads back to the same rule`(rule: TaskRecurrence, text: String) {
        assertThat(writer.write(rule)).isEqualTo(text)
        assertThat(parser.parse(text, writer.language)?.rule).isEqualTo(rule)
    }

    companion object {
        private fun rule(kind: RecurrenceKind, every: Int? = null, day: Int? = null, month: Int? = null) =
            TaskRecurrence(kind, every, day, month, dueWithinDays = 0)

        @JvmStatic
        fun rules(): List<Arguments> = listOf(
            Arguments.of(rule(RecurrenceKind.EVERY_N_DAYS, every = 1), "every day"),
            Arguments.of(rule(RecurrenceKind.EVERY_N_DAYS, every = 3), "every 3 days"),
            Arguments.of(rule(RecurrenceKind.EVERY_N_DAYS, every = 7), "every week"),
            Arguments.of(rule(RecurrenceKind.EVERY_N_DAYS, every = 14), "every 2 weeks"),
            Arguments.of(rule(RecurrenceKind.EVERY_N_MONTHS, every = 1), "every month"),
            Arguments.of(rule(RecurrenceKind.EVERY_N_MONTHS, every = 6), "every 6 months"),
            Arguments.of(rule(RecurrenceKind.EVERY_N_MONTHS, every = 12), "every year"),
            Arguments.of(rule(RecurrenceKind.EVERY_N_MONTHS, every = 24), "every 24 months"),
            Arguments.of(rule(RecurrenceKind.WEEKLY, day = 5), "every friday"),
            Arguments.of(rule(RecurrenceKind.WEEKLY, day = 7), "every sunday"),
            Arguments.of(rule(RecurrenceKind.MONTHLY, day = 1), "every 1st"),
            Arguments.of(rule(RecurrenceKind.MONTHLY, day = 2), "every 2nd"),
            Arguments.of(rule(RecurrenceKind.MONTHLY, day = 13), "every 13th"),
            Arguments.of(rule(RecurrenceKind.MONTHLY, day = 23), "every 23rd"),
            Arguments.of(rule(RecurrenceKind.MONTHLY, day = 31), "every last day"),
            Arguments.of(rule(RecurrenceKind.YEARLY, month = 1, day = 31), "every jan 31"),
            Arguments.of(rule(RecurrenceKind.YEARLY, month = 9, day = 5), "every sep 5"),
        )
    }
}
