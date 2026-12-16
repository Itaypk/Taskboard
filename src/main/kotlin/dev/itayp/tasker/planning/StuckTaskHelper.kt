package dev.itayp.tasker.planning

import dev.itayp.tasker.channel.ChannelInbound
import dev.itayp.tasker.channel.ChannelMessage
import dev.itayp.tasker.channel.ChoiceOption
import dev.itayp.tasker.channel.MessageFormatter
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.UserSettingsService
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.context.MessageSource
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

/**
 * The stuck-task helper (GitHub issue #232, `docs/PROACTIVE-TASK-HELPER.md`): at the start of a
 * planning session, it picks one task that keeps slipping or that the user keeps passing on, asks
 * what's in the way, and turns the answer into something the planner can use.
 *
 * Deterministic and LLM-free, like the reconcile sweep: [WeeklyPlanningOrchestrator] holds the
 * [HelperState] and forwards each reply to [answer]. The answers that need a conversation ("too big",
 * "dreading", or the user's own words) end as an outcome the planner opens with, guided by
 * `prompts/weekly-planning/task-helper-guidance.md`.
 */
@Service
class StuckTaskHelper(
    private val plannerTaskSelector: PlannerTaskSelector,
    private val userSettingsService: UserSettingsService,
    private val backlogTaskService: BacklogTaskService,
    private val messageSource: MessageSource,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(StuckTaskHelper::class.java)

    /**
     * Picks the task to ask about this session and records the offer (both cooldowns start now), or
     * returns null when the helper stays quiet: turned off, asked within the last month, a skip or
     * heavy week, or nothing stuck. [capacityOptionId] is the capacity button the user picked, null
     * when they typed an answer instead.
     *
     * [unfinished] is last week's reconcile queue: a stuck task in it is asked about here instead.
     */
    fun offer(
        userId: UUID,
        today: LocalDate,
        capacityOptionId: String?,
        unfinished: List<UnfinishedPlannedTask>,
        formatter: MessageFormatter,
    ): HelperState? {
        if (capacityOptionId in QUIET_CAPACITY) return null
        val settings = userSettingsService.getOrCreate(userId)
        if (!settings.taskHelperEnabled) return null
        val now = clock.instant()
        val lastOffered = userSettingsService.taskHelperLastOfferedAt(userId)
        if (lastOffered != null && lastOffered.isAfter(now.minus(USER_INTERVAL))) return null

        val task = plannerTaskSelector.findStuckTask(userId, today, THRESHOLD, now.minus(TASK_COOLDOWN))
            ?: return null
        userSettingsService.markTaskHelperOffered(userId, now)
        backlogTaskService.recordHelperOffered(userId, task.id, now)
        count("offered")

        val stuck = StuckTask(
            taskId = task.id,
            title = task.title,
            description = task.description,
            signal = if (task.declineCount > task.rescheduleCount) StuckSignal.DECLINED else StuckSignal.SLIPPED,
            count = maxOf(task.rescheduleCount, task.declineCount),
            inReconcile = unfinished.any { it.taskId == task.id },
        )
        log.info("Stuck-task helper offered task {} ({}={})", stuck.taskId, stuck.signal, stuck.count)
        val locale = Locale.forLanguageTag(settings.preferredLanguage)
        return HelperState(stuck, HelperStep.OFFER, buildMessage(stuck, HelperStep.OFFER, locale, formatter))
    }

    /** Applies one reply: either the next question, or the helper is done with an [HelperOutcome]. */
    fun answer(userId: UUID, state: HelperState, inbound: ChannelInbound, formatter: MessageFormatter): HelperReply {
        val task = state.task
        val optionId = when (inbound) {
            is ChannelInbound.Selection -> inbound.optionId.takeIf { inbound.freeText.isNullOrBlank() }
            is ChannelInbound.Text, is ChannelInbound.Media -> null
        }
        // Typed words, at any step, go to the planner as they are: it can read "my brother has the
        // ladder until March" better than a fixed list of buttons can.
        if (optionId == null) {
            val words = when (inbound) {
                is ChannelInbound.Selection -> inbound.freeText.orEmpty()
                is ChannelInbound.Text -> inbound.text
                is ChannelInbound.Media -> inbound.caption.orEmpty()
            }.trim()
            return finish(if (words.isEmpty()) HelperOutcome.KeptAsIs(task) else HelperOutcome.InOwnWords(task, words))
        }

        val locale = userSettingsService.getLocale(userId)
        fun next(step: HelperStep) = HelperReply.Next(state.copy(step = step, message = buildMessage(task, step, locale, formatter)))

        return when (state.step) {
            HelperStep.OFFER -> when (optionId) {
                LOOK -> next(HelperStep.DIAGNOSIS)
                DONE -> finish(HelperOutcome.Done(task)).also { backlogTaskService.markDone(userId, task.taskId) }
                ARCHIVE -> finish(HelperOutcome.Archived(task)).also { backlogTaskService.archive(userId, task.taskId) }
                else -> finish(HelperOutcome.KeptAsIs(task))
            }
            HelperStep.DIAGNOSIS -> when (optionId) {
                TOO_BIG -> finish(HelperOutcome.TooBig(task))
                NOT_YET -> next(HelperStep.START_LATER)
                DREADING -> finish(HelperOutcome.Dreading(task))
                NOT_IMPORTANT -> next(HelperStep.LET_GO)
                else -> finish(HelperOutcome.JustBusy(task))
            }
            HelperStep.START_LATER -> {
                val zone = runCatching { ZoneId.of(userSettingsService.getOrCreate(userId).timeZone) }.getOrDefault(ZoneOffset.UTC)
                val today = LocalDate.ofInstant(clock.instant(), zone)
                val date = when (optionId) {
                    LATER_TWO_WEEKS -> today.plusWeeks(2)
                    LATER_MONTH -> today.plusMonths(1)
                    else -> today.plusWeeks(1)
                }
                backlogTaskService.startLater(userId, task.taskId, date)
                val dateText = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
                val ack = messageSource.getMessage(
                    "planning.helper.later.ack", arrayOf(formatter.bold(task.title), dateText), locale,
                )
                finish(HelperOutcome.StartsLater(task, date), ack)
            }
            HelperStep.LET_GO -> when (optionId) {
                LET_GO_HIDE -> finish(HelperOutcome.StoppedSuggesting(task))
                    .also { backlogTaskService.hideFromAssistant(userId, task.taskId) }
                else -> finish(HelperOutcome.Archived(task)).also { backlogTaskService.archive(userId, task.taskId) }
            }
        }
    }

    private fun finish(outcome: HelperOutcome, ack: String? = null): HelperReply.Finished {
        count(outcome.metricName)
        log.debug("Stuck-task helper finished task {} with '{}'", outcome.task.taskId, outcome.metricName)
        return HelperReply.Finished(outcome, ack)
    }

    private fun count(outcome: String) {
        meterRegistry.counter(METRIC, "outcome", outcome).increment()
    }

    private fun buildMessage(task: StuckTask, step: HelperStep, locale: Locale, formatter: MessageFormatter): ChannelMessage.Choice {
        fun msg(key: String, vararg args: Any) = messageSource.getMessage(key, args, locale)
        fun option(id: String, key: String) = ChoiceOption(id, msg(key))
        val title = formatter.bold(task.title)
        return when (step) {
            HelperStep.OFFER -> ChannelMessage.Choice(
                prompt = msg(if (task.signal == StuckSignal.DECLINED) "planning.helper.offer.declined" else "planning.helper.offer.slipped", title),
                options = listOfNotNull(
                    option(LOOK, "planning.helper.option.look"),
                    if (task.inReconcile) option(DONE, "planning.helper.option.done") else null,
                    option(KEEP, "planning.helper.option.keep"),
                    option(ARCHIVE, "planning.helper.option.archive"),
                ),
            )
            HelperStep.DIAGNOSIS -> ChannelMessage.Choice(
                prompt = msg("planning.helper.diagnosis.question"),
                options = listOf(
                    option(TOO_BIG, "planning.helper.diagnosis.too_big"),
                    option(NOT_YET, "planning.helper.diagnosis.not_yet"),
                    option(DREADING, "planning.helper.diagnosis.dreading"),
                    option(NOT_IMPORTANT, "planning.helper.diagnosis.not_important"),
                    option(BUSY, "planning.helper.diagnosis.busy"),
                ),
            )
            HelperStep.START_LATER -> ChannelMessage.Choice(
                prompt = msg("planning.helper.later.question", title),
                options = listOf(
                    option(LATER_WEEK, "planning.helper.later.week"),
                    option(LATER_TWO_WEEKS, "planning.helper.later.two_weeks"),
                    option(LATER_MONTH, "planning.helper.later.month"),
                ),
            )
            HelperStep.LET_GO -> ChannelMessage.Choice(
                prompt = msg("planning.helper.let_go.question", title),
                options = listOf(
                    option(LET_GO_ARCHIVE, "planning.helper.let_go.archive"),
                    option(LET_GO_HIDE, "planning.helper.let_go.hide"),
                ),
            )
        }
    }

    companion object {
        /** `reschedule_count` or `decline_count` at which a task counts as stuck. */
        const val THRESHOLD = 3

        /** At most one offer a month per user. */
        val USER_INTERVAL: Duration = Duration.ofDays(30)

        /** Once asked about, whatever the answer, a task is left alone for eight weeks. */
        val TASK_COOLDOWN: Duration = Duration.ofDays(56)

        const val METRIC = "tasker.planning.task_helper"

        /** Capacity answers on which the helper stays quiet: there's no room for it in those weeks. */
        private val QUIET_CAPACITY = setOf("skip", "heavy")

        // Option ids (stable; bound in [answer]).
        const val LOOK = "look"
        const val DONE = "done"
        const val KEEP = "keep"
        const val ARCHIVE = "archive"
        const val TOO_BIG = "too_big"
        const val NOT_YET = "not_yet"
        const val DREADING = "dreading"
        const val NOT_IMPORTANT = "not_important"
        const val BUSY = "busy"
        const val LATER_WEEK = "week"
        const val LATER_TWO_WEEKS = "two_weeks"
        const val LATER_MONTH = "month"
        const val LET_GO_ARCHIVE = "archive"
        const val LET_GO_HIDE = "hide"
    }
}

enum class StuckSignal { SLIPPED, DECLINED }

/** The task the helper asks about. [inReconcile]: it's also in last week's unfinished list. */
data class StuckTask(
    val taskId: UUID,
    val title: String,
    val description: String?,
    val signal: StuckSignal,
    val count: Int,
    val inReconcile: Boolean,
) {
    fun asCarryOver() = UnfinishedPlannedTask(taskId, title)
}

enum class HelperStep { OFFER, DIAGNOSIS, START_LATER, LET_GO }

/** Where the helper is: the task, the question on screen, and that question as sent (for a web reload). */
data class HelperState(
    val task: StuckTask,
    val step: HelperStep,
    val message: ChannelMessage.Choice,
)

sealed interface HelperReply {
    data class Next(val state: HelperState) : HelperReply

    /** [ack] is a short confirmation to send before moving on, when the outcome needs one. */
    data class Finished(val outcome: HelperOutcome, val ack: String? = null) : HelperReply
}

/** How the helper ended. Only some outcomes reach the planner; see [WeeklyPlanningOrchestrator]. */
sealed interface HelperOutcome {
    val task: StuckTask
    val metricName: String

    data class KeptAsIs(override val task: StuckTask) : HelperOutcome { override val metricName = "kept" }
    data class Done(override val task: StuckTask) : HelperOutcome { override val metricName = "done" }
    data class Archived(override val task: StuckTask) : HelperOutcome { override val metricName = "archived" }
    data class StartsLater(override val task: StuckTask, val date: LocalDate) : HelperOutcome { override val metricName = "start_later" }
    data class StoppedSuggesting(override val task: StuckTask) : HelperOutcome { override val metricName = "stop_suggesting" }
    data class JustBusy(override val task: StuckTask) : HelperOutcome { override val metricName = "busy" }

    /** The outcomes the planner opens the conversation with, following the guidance template. */
    sealed interface NeedsPlanner : HelperOutcome

    data class TooBig(override val task: StuckTask) : NeedsPlanner { override val metricName = "too_big" }
    data class Dreading(override val task: StuckTask) : NeedsPlanner { override val metricName = "dreading" }
    data class InOwnWords(override val task: StuckTask, val words: String) : NeedsPlanner { override val metricName = "own_words" }
}
