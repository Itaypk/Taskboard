package dev.itayp.tasker.taskexport

import dev.itayp.tasker.model.RecurrenceKind
import dev.itayp.tasker.model.TaskRecurrence
import org.springframework.stereotype.Component
import java.time.DayOfWeek
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale

/**
 * Writes a recurrence rule as the free text other apps read ("every friday"). The reverse of
 * `RecurrenceTextParser`, and behind an interface for the same reason: a format that needs another
 * language or phrasing swaps the bean without touching the format writers.
 */
interface RecurrenceTextWriter {
    /** [language] is the text's language code, as the format will declare it (e.g. Todoist's `DATE_LANG`). */
    val language: String

    /**
     * The rule as text. It says only when the task comes back: when it's due ([TaskRecurrence.dueWithinDays])
     * isn't part of it, so the caller warns when that isn't the occurrence day.
     */
    fun write(rule: TaskRecurrence): String
}

/**
 * English phrasings that `SimpleEnglishRecurrenceParser` reads back to the same rule, and that
 * Todoist understands: `every 3 days`, `every 2 weeks`, `every friday`, `every 15th`,
 * `every last day`, `every jan 31`.
 */
@Component
class SimpleEnglishRecurrenceWriter : RecurrenceTextWriter {
    override val language = "en"

    override fun write(rule: TaskRecurrence): String = when (rule.kind) {
        RecurrenceKind.EVERY_N_DAYS -> {
            val days = rule.every ?: 1
            when {
                days == 1 -> "every day"
                days == DAYS_PER_WEEK -> "every week"
                days % DAYS_PER_WEEK == 0 -> "every ${days / DAYS_PER_WEEK} weeks"
                else -> "every $days days"
            }
        }
        RecurrenceKind.EVERY_N_MONTHS -> when (val months = rule.every ?: 1) {
            1 -> "every month"
            MONTHS_PER_YEAR -> "every year"
            else -> "every $months months"
        }
        RecurrenceKind.WEEKLY -> "every " + DayOfWeek.of(rule.day ?: 1).getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase(Locale.ROOT)
        RecurrenceKind.MONTHLY -> rule.day.let { day ->
            if (day == null || day >= LAST_DAY_OF_MONTH) "every last day" else "every ${ordinal(day)}"
        }
        RecurrenceKind.YEARLY -> {
            val month = Month.of(rule.month ?: 1).getDisplayName(TextStyle.SHORT, Locale.ENGLISH).lowercase(Locale.ROOT)
            "every $month ${rule.day ?: 1}"
        }
    }

    private fun ordinal(n: Int): String = n.toString() + when {
        n % 100 in 11..13 -> "th"
        n % 10 == 1 -> "st"
        n % 10 == 2 -> "nd"
        n % 10 == 3 -> "rd"
        else -> "th"
    }

    private companion object {
        const val DAYS_PER_WEEK = 7
        const val MONTHS_PER_YEAR = 12
        const val LAST_DAY_OF_MONTH = 31
    }
}
