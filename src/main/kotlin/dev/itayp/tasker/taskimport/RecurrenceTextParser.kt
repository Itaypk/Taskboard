package dev.itayp.tasker.taskimport

import dev.itayp.tasker.model.RecurrenceKind
import dev.itayp.tasker.model.TaskRecurrence
import org.springframework.stereotype.Component
import java.time.DayOfWeek
import java.time.Month
import java.util.Locale

/**
 * Reads a source app's free-text recurrence ("every friday", "every 3 months") into one of our rules.
 * Behind an interface so a fuller parser (more phrasings, more languages) can replace the simple one
 * without touching the format parsers.
 */
interface RecurrenceTextParser {
    /**
     * Returns null when [text] isn't a recurrence this parser can map exactly. [language] is the
     * source's language code for the text (e.g. Todoist's `DATE_LANG`), null when unknown.
     */
    fun parse(text: String, language: String?): ParsedRecurrence?
}

/**
 * [timeOfDay] is the "at 13:00" part we dropped, since a rule has no time; the caller keeps it in
 * the description so nothing is lost silently.
 */
data class ParsedRecurrence(val rule: TaskRecurrence, val timeOfDay: String? = null)

/**
 * A deliberately small, English-only set of phrasings, all due on the day they come back
 * (`dueWithinDays = 0`). Anything else (several weekdays, "every weekday", "every 2nd monday",
 * start/end dates) returns null and is kept as text.
 *
 * Mapping notes, since our rules and Todoist's differ:
 * - "every week" / "every N weeks" and "every month" / "every year" carry no anchor day (Todoist
 *   doesn't export the start date), so they become interval rules (every 7·N days, every N or 12
 *   months) counted from today.
 * - A leading `every!` (Todoist's "count from completion") reads the same as `every`; interval
 *   rules already count from completion.
 */
@Component
class SimpleEnglishRecurrenceParser : RecurrenceTextParser {

    override fun parse(text: String, language: String?): ParsedRecurrence? {
        if (language != null && !language.lowercase(Locale.ROOT).startsWith("en")) return null
        var phrase = text.trim().lowercase(Locale.ROOT).replace(WHITESPACE, " ")
        val time = TIME_SUFFIX.find(phrase)
        val timeOfDay = time?.groupValues?.get(1)
        if (time != null) phrase = phrase.substring(0, time.range.first).trim()
        val rule = parsePhrase(phrase) ?: return null
        if (rule.validationError() != null) return null
        return ParsedRecurrence(rule, timeOfDay)
    }

    private fun parsePhrase(phrase: String): TaskRecurrence? {
        ALIASES[phrase]?.let { return it }
        val body = EVERY.matchEntire(phrase)?.groupValues?.get(1) ?: return null
        ALIASES["every $body"]?.let { return it }

        INTERVAL.matchEntire(body)?.let { m ->
            val n = m.groupValues[1].let { if (it == "other") 2 else it.toInt() }
            return when (m.groupValues[2]) {
                "day" -> interval(RecurrenceKind.EVERY_N_DAYS, n)
                "week" -> interval(RecurrenceKind.EVERY_N_DAYS, n * DAYS_PER_WEEK)
                "month" -> interval(RecurrenceKind.EVERY_N_MONTHS, n)
                "year" -> interval(RecurrenceKind.EVERY_N_MONTHS, n * MONTHS_PER_YEAR)
                else -> null
            }
        }
        weekday(body)?.let { return TaskRecurrence(RecurrenceKind.WEEKLY, day = it.value, dueWithinDays = 0) }
        DAY_OF_MONTH.matchEntire(body)?.let { m ->
            return TaskRecurrence(RecurrenceKind.MONTHLY, day = m.groupValues[1].toInt(), dueWithinDays = 0)
        }
        if (body == "last day" || body == "month on the last day") {
            return TaskRecurrence(RecurrenceKind.MONTHLY, day = LAST_DAY_OF_MONTH, dueWithinDays = 0)
        }
        return yearly(body)
    }

    private fun interval(kind: RecurrenceKind, every: Int) = TaskRecurrence(kind, every = every, dueWithinDays = 0)

    private fun weekday(word: String): DayOfWeek? = DayOfWeek.entries.find { day ->
        val name = day.name.lowercase(Locale.ROOT)
        word == name || word == name.take(3) || word == "${name}s"
    }

    /** "jan 31", "january 31st", "31 jan", "31st of january". */
    private fun yearly(body: String): TaskRecurrence? {
        val m = MONTH_DAY.matchEntire(body) ?: DAY_MONTH.matchEntire(body) ?: return null
        val monthWord = m.groups["month"]!!.value
        val month = Month.entries.find { monthWord == it.name.lowercase(Locale.ROOT) || monthWord == it.name.lowercase(Locale.ROOT).take(3) }
            ?: return null
        return TaskRecurrence(RecurrenceKind.YEARLY, month = month.value, day = m.groups["day"]!!.value.toInt(), dueWithinDays = 0)
    }

    private companion object {
        const val DAYS_PER_WEEK = 7
        const val MONTHS_PER_YEAR = 12
        const val LAST_DAY_OF_MONTH = 31

        val WHITESPACE = Regex("\\s+")
        val EVERY = Regex("every!? (.+)")
        val TIME_SUFFIX = Regex("""\s+(?:at|@)\s+(\d{1,2}(?::\d{2})?\s*(?:am|pm)?)$""")
        val INTERVAL = Regex("""(\d{1,4}|other) (day|week|month|year)s?""")
        val DAY_OF_MONTH = Regex("""(?:month on the )?(\d{1,2})(?:st|nd|rd|th)""")
        val MONTH_DAY = Regex("""(?<month>[a-z]+) (?<day>\d{1,2})(?:st|nd|rd|th)?""")
        val DAY_MONTH = Regex("""(?<day>\d{1,2})(?:st|nd|rd|th)? (?:of )?(?<month>[a-z]+)""")

        val ALIASES: Map<String, TaskRecurrence> = mapOf(
            "daily" to TaskRecurrence(RecurrenceKind.EVERY_N_DAYS, every = 1, dueWithinDays = 0),
            "every day" to TaskRecurrence(RecurrenceKind.EVERY_N_DAYS, every = 1, dueWithinDays = 0),
            "weekly" to TaskRecurrence(RecurrenceKind.EVERY_N_DAYS, every = DAYS_PER_WEEK, dueWithinDays = 0),
            "every week" to TaskRecurrence(RecurrenceKind.EVERY_N_DAYS, every = DAYS_PER_WEEK, dueWithinDays = 0),
            "monthly" to TaskRecurrence(RecurrenceKind.EVERY_N_MONTHS, every = 1, dueWithinDays = 0),
            "every month" to TaskRecurrence(RecurrenceKind.EVERY_N_MONTHS, every = 1, dueWithinDays = 0),
            "yearly" to TaskRecurrence(RecurrenceKind.EVERY_N_MONTHS, every = MONTHS_PER_YEAR, dueWithinDays = 0),
            "annually" to TaskRecurrence(RecurrenceKind.EVERY_N_MONTHS, every = MONTHS_PER_YEAR, dueWithinDays = 0),
            "every year" to TaskRecurrence(RecurrenceKind.EVERY_N_MONTHS, every = MONTHS_PER_YEAR, dueWithinDays = 0),
        )
    }
}
