package dev.itayp.tasker.taskimport

import dev.itayp.tasker.crypto.BoardCryptoService
import dev.itayp.tasker.jpa.BacklogTaskCategoryEntity
import dev.itayp.tasker.jpa.BacklogTaskEntity
import dev.itayp.tasker.jpa.BacklogTaskTagEntity
import dev.itayp.tasker.limits.UsageLimit
import dev.itayp.tasker.limits.UsageLimitException
import dev.itayp.tasker.limits.UsageLimitService
import dev.itayp.tasker.model.CategoryColor
import dev.itayp.tasker.model.TagColor
import dev.itayp.tasker.model.TaskRecurrence
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.model.request.TaskUrl
import dev.itayp.tasker.planning.BacklogTaskChangeService
import dev.itayp.tasker.repository.BacklogTaskCategoryRepository
import dev.itayp.tasker.repository.BacklogTaskRepository
import dev.itayp.tasker.repository.BacklogTaskTagRepository
import dev.itayp.tasker.repository.UserRepository
import dev.itayp.tasker.service.BoardService
import dev.itayp.tasker.service.RecurrenceCalculator
import dev.itayp.tasker.service.SortKeyGenerator
import org.springframework.context.MessageSource
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.text.Normalizer
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

/**
 * The single writer of the external import pipeline (#405): it fits an [PortableProject] to our
 * limits and board model ([plan]), and writes the result ([write]). Parsers never touch the database,
 * and this never knows which format a project came from beyond its display name.
 *
 * Planning is pure apart from reading the target board, so the summary step and the real import run
 * the same code and agree on every count.
 */
@Component
class TaskImportWriter(
    private val taskRepository: BacklogTaskRepository,
    private val categoryRepository: BacklogTaskCategoryRepository,
    private val tagRepository: BacklogTaskTagRepository,
    private val boardService: BoardService,
    private val boardCrypto: BoardCryptoService,
    private val taskChangeService: BacklogTaskChangeService,
    private val userRepository: UserRepository,
    private val messageSource: MessageSource,
    private val usageLimitService: UsageLimitService,
    private val clock: Clock,
) {

    /**
     * Fits [project] to [target]: groups become categories, labels become tags, leftovers and
     * sub-tasks are written into descriptions, over-long values are cut, and (unless
     * [includeDuplicates]) tasks matching one already on the board are set aside.
     *
     * Checks the usage limits (#431) for everything the plan would create, so the summary step
     * already answers with the limit and nothing is half-written. Throws [UsageLimitException].
     */
    @Transactional(readOnly = true)
    fun plan(
        userId: UUID,
        project: PortableProject,
        target: ImportTarget,
        format: ImportFormat,
        includeDuplicates: Boolean,
        locale: Locale,
    ): ImportPlan {
        val existingCategories = (target as? ImportTarget.ExistingBoard)
            ?.let { categoryRepository.findAllByBoardId(it.boardId).mapNotNull { c -> c.label } }.orEmpty()
        val existingTags = (target as? ImportTarget.ExistingBoard)
            ?.let { tagRepository.findAllByBoardId(it.boardId).mapNotNull { t -> t.label } }.orEmpty()
        val existingKeys = if (includeDuplicates || target !is ImportTarget.ExistingBoard) emptySet()
        else existingDuplicateKeys(target.boardId)

        val fallbackCategory = message("taskimport.category.fallback", locale)
        val prepared = project.tasks.filter { it.title.isNotBlank() }.map { prepare(it, fallbackCategory, format, locale) }
        val (duplicates, toImport) = prepared.partition { it.duplicateKey in existingKeys }

        val plan = ImportPlan(
            target = target,
            tasks = toImport,
            duplicates = duplicates,
            newCategories = newLabels(toImport.map { it.category }, existingCategories),
            newTags = newLabels(toImport.flatMap { it.tags }, existingTags),
        )
        requireWithinLimits(userId, plan)
        return plan
    }

    private fun requireWithinLimits(userId: UUID, plan: ImportPlan) {
        val open = plan.tasks.count { it.source.recurrence != null || it.source.status == TaskStatus.TODO }
        val total = plan.tasks.size
        when (val target = plan.target) {
            is ImportTarget.NewBoard -> {
                usageLimitService.requireRoomForBoards(userId)
                usageLimitService.requireWithin(UsageLimit.OPEN_TASKS_PER_BOARD, open)
                usageLimitService.requireWithin(UsageLimit.TOTAL_TASKS_PER_BOARD, total)
                usageLimitService.requireWithin(UsageLimit.CATEGORIES_PER_BOARD, plan.newCategories.size)
                usageLimitService.requireWithin(UsageLimit.TAGS_PER_BOARD, plan.newTags.size)
            }
            is ImportTarget.ExistingBoard -> {
                usageLimitService.requireRoomOnBoard(target.boardId, open = open, total = total)
                usageLimitService.requireRoomForCategories(target.boardId, plan.newCategories.size)
                usageLimitService.requireRoomForTags(target.boardId, plan.newTags.size)
            }
        }
        usageLimitService.requireRoomOnAccount(userId, open)
    }

    /**
     * Writes [plan] for [userId] and returns the board it landed on. [today] is the user's local
     * date, which a recurring task's first occurrence counts from.
     */
    @Transactional
    fun write(userId: UUID, plan: ImportPlan, today: LocalDate): UUID {
        val boardId = when (val target = plan.target) {
            is ImportTarget.NewBoard -> boardService.createBoardWithoutCategories(userId, target.name)
            is ImportTarget.ExistingBoard -> target.boardId
        }
        val categories = resolveCategories(boardId, plan.tasks.map { it.category })
        val tags = resolveTags(boardId, plan.tasks.flatMap { it.tags })
        val sortKeys = appendKeys(boardId, plan.tasks.size)
        val now = Instant.now(clock)

        plan.tasks.forEachIndexed { i, task ->
            taskRepository.save(BacklogTaskEntity().apply {
                this.boardId = boardId
                this.title = boardCrypto.encrypt(boardId, task.title)
                this.description = boardCrypto.encrypt(boardId, task.description)
                this.priority = task.source.priority
                this.estimatedMinutes = task.source.estimatedMinutes
                this.url = task.source.url?.trim()?.takeIf { it.length <= MAX_URL && TaskUrl.isAcceptable(it) }
                // A recurring task is never stored DONE (BacklogTaskService does the same).
                this.status = if (task.source.recurrence != null) TaskStatus.TODO else task.source.status
                this.category = categories.getValue(task.category.lowercase(Locale.ROOT))
                this.tags = task.tags.map { tags.getValue(it.lowercase(Locale.ROOT)) }.toMutableSet()
                this.sortKey = sortKeys[i]
                this.createdAt = now
                applySchedule(this, task.source.recurrence, task.source.deadline, today)
            })
        }
        // No per-task change events: they brief the next planning session verbatim, and a
        // 2,000-task import would flood that prompt. The watermarks still make open tabs refetch.
        taskChangeService.bumpWatermark(boardId)
        if (plan.newCategories.isNotEmpty()) taskChangeService.bumpCategories(boardId)
        if (plan.newTags.isNotEmpty()) taskChangeService.bumpTags(boardId)
        if (plan.tasks.isNotEmpty()) userRepository.stampEngagedAt(userId, now)
        return boardId
    }

    private fun prepare(task: PortableTask, fallbackCategory: String, format: ImportFormat, locale: Locale): PreparedTask {
        val truncation = Truncation()
        val title = truncation.cut(task.title.trim(), MAX_TITLE)
        val description = renderDescription(task, format, locale)?.let { truncation.cut(it, MAX_DESCRIPTION) }
        val category = truncation.cut(task.group?.trim()?.ifEmpty { null } ?: fallbackCategory, MAX_LABEL)
        val tags = task.labels.map { truncation.cut(it.trim(), MAX_LABEL) }.filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .let { if (it.size > MAX_TAGS_PER_TASK) { truncation.truncated = true; it.take(MAX_TAGS_PER_TASK) } else it }
        return PreparedTask(
            source = task,
            title = title,
            description = description,
            category = category,
            tags = tags,
            hasLeftovers = task.leftovers.isNotEmpty(),
            truncated = truncation.truncated,
            duplicateKey = duplicateKey(title, task.deadline, task.recurrence != null),
        )
    }

    /**
     * The source description, then the sub-task checklist, comments, and the values we have no
     * field for, each under a localized heading so the user can tell what came from where.
     */
    private fun renderDescription(task: PortableTask, format: ImportFormat, locale: Locale): String? {
        val blocks = mutableListOf<String>()
        task.description?.trim()?.takeIf { it.isNotEmpty() }?.let { blocks += it }
        if (task.checklist.isNotEmpty()) {
            blocks += task.checklist.joinToString("\n") { item ->
                "  ".repeat(item.depth) + (if (item.done) "- [x] " else "- [ ] ") + item.text.trim().replace(NEWLINES, " ")
            }
        }
        if (task.comments.isNotEmpty()) {
            blocks += message("taskimport.description.comments", locale) + "\n" +
                task.comments.joinToString("\n") { "- " + it.trim().replace(NEWLINES, "\n  ") }
        }
        if (task.leftovers.isNotEmpty()) {
            blocks += message("taskimport.description.leftovers", locale, format.displayName) + "\n" +
                task.leftovers.joinToString("\n") { "- " + message(it.kind.messageKey, locale) + ": " + it.value.trim() }
        }
        return blocks.joinToString("\n\n").ifEmpty { null }
    }

    /**
     * Best effort, by content only (#405): the normalized title plus the deadline, or plus
     * "recurring" for a recurring task, whose stored deadline moves with each occurrence.
     */
    private fun duplicateKey(title: String, deadline: LocalDate?, recurring: Boolean): String {
        val normalized = Normalizer.normalize(title, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT).replace(WHITESPACE, " ").trim()
        return "$normalized|" + if (recurring) "recurring" else deadline?.toString().orEmpty()
    }

    private fun existingDuplicateKeys(boardId: UUID): Set<String> =
        taskRepository.findAllByBoardIdOrderBySortKeyAsc(boardId).filterNot { it.tutorial }.mapTo(HashSet()) {
            duplicateKey(boardCrypto.decrypt(boardId, it.title).orEmpty(), it.deadline, it.recurrence != null)
        }

    private fun newLabels(wanted: List<String>, existing: List<String>): List<String> {
        val known = existing.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        return wanted.distinctBy { it.lowercase(Locale.ROOT) }.filterNot { it.lowercase(Locale.ROOT) in known }
    }

    /** Matches categories by label, case-insensitively, creating the missing ones. Keyed by lowercase label. */
    private fun resolveCategories(boardId: UUID, labels: List<String>): Map<String, BacklogTaskCategoryEntity> {
        val byLabel = categoryRepository.findAllByBoardId(boardId)
            .associateByTo(LinkedHashMap()) { it.label.orEmpty().lowercase(Locale.ROOT) }
        val colors = CategoryColor.entries
        labels.distinctBy { it.lowercase(Locale.ROOT) }.forEach { label ->
            byLabel.getOrPut(label.lowercase(Locale.ROOT)) {
                categoryRepository.save(BacklogTaskCategoryEntity().apply {
                    this.boardId = boardId
                    this.label = label
                    this.swatchId = colors[byLabel.size % colors.size]
                })
            }
        }
        return byLabel
    }

    /** Same as [resolveCategories], for tags. */
    private fun resolveTags(boardId: UUID, labels: List<String>): Map<String, BacklogTaskTagEntity> {
        val byLabel = tagRepository.findAllByBoardId(boardId)
            .associateByTo(LinkedHashMap()) { it.label.orEmpty().lowercase(Locale.ROOT) }
        val colors = TagColor.entries
        labels.distinctBy { it.lowercase(Locale.ROOT) }.forEach { label ->
            byLabel.getOrPut(label.lowercase(Locale.ROOT)) {
                tagRepository.save(BacklogTaskTagEntity().apply {
                    this.boardId = boardId
                    this.label = label
                    this.colorId = colors[byLabel.size % colors.size]
                })
            }
        }
        return byLabel
    }

    /**
     * [count] keys after every task already on the board, in file order. Appending one at a time
     * would grow each key by a character, so the new keys extend the board's last key with an
     * evenly spread suffix instead.
     */
    private fun appendKeys(boardId: UUID, count: Int): List<String> {
        val tail = taskRepository.findMaxSortKeyByBoardId(boardId) ?: return SortKeyGenerator.spreadKeys(count)
        return SortKeyGenerator.spreadKeys(count).map { tail + it }
    }

    /** Mirrors BacklogTaskService.applySchedule: a rule derives the next occurrence and deadline. */
    private fun applySchedule(entity: BacklogTaskEntity, rule: TaskRecurrence?, deadline: LocalDate?, today: LocalDate) {
        entity.recurrence = rule
        if (rule == null) {
            entity.deadline = deadline
        } else {
            val occurrence = RecurrenceCalculator.firstOccurrence(rule, today)
            entity.relevantFrom = occurrence
            entity.deadline = RecurrenceCalculator.deadlineFor(rule, occurrence)
        }
    }

    private fun message(key: String, locale: Locale, vararg args: Any): String =
        messageSource.getMessage(key, args, locale)

    /** Cuts values to our limits, remembering whether it had to. */
    private class Truncation {
        var truncated = false

        fun cut(value: String, max: Int): String {
            if (value.length <= max) return value
            truncated = true
            return value.cutTo(max)
        }
    }

    companion object {
        /** The same limits the task and category/tag APIs enforce. */
        const val MAX_TITLE = 500
        const val MAX_DESCRIPTION = 5000
        const val MAX_URL = 2000
        const val MAX_LABEL = 64
        const val MAX_TAGS_PER_TASK = 32
        private val WHITESPACE = Regex("\\s+")
        private val NEWLINES = Regex("\\r?\\n")
    }
}

/** The first [max] chars of this string, without splitting a surrogate pair at the cut. */
internal fun String.cutTo(max: Int): String {
    if (length <= max) return this
    val end = if (Character.isHighSurrogate(this[max - 1])) max - 1 else max
    return substring(0, end)
}

/** Where an import lands. */
sealed interface ImportTarget {
    val name: String

    data class NewBoard(override val name: String) : ImportTarget
    data class ExistingBoard(val boardId: UUID, override val name: String) : ImportTarget
}

/** A task fitted to our limits, ready to write. */
data class PreparedTask(
    val source: PortableTask,
    val title: String,
    val description: String?,
    val category: String,
    val tags: List<String>,
    val hasLeftovers: Boolean,
    val truncated: Boolean,
    val duplicateKey: String,
)

data class ImportPlan(
    val target: ImportTarget,
    val tasks: List<PreparedTask>,
    val duplicates: List<PreparedTask>,
    /** Category and tag labels the import would create on the target board. */
    val newCategories: List<String>,
    val newTags: List<String>,
)
