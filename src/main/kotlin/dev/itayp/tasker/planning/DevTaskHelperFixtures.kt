package dev.itayp.tasker.planning

import dev.itayp.tasker.ai.access.AiAccessService
import dev.itayp.tasker.crypto.BoardCryptoService
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.repository.BacklogTaskRepository
import dev.itayp.tasker.repository.UserSettingsRepository
import dev.itayp.tasker.service.BoardMembershipService
import dev.itayp.tasker.service.BoardService
import dev.itayp.tasker.service.UserSettingsService
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/**
 * Dev-only fixtures for trying the stuck-task helper (#232) against a real assistant from
 * `dev-planning.html`: shows what the helper sees, fakes slip/pass counts so a task crosses
 * [StuckTaskHelper.THRESHOLD], and clears the cooldowns that would otherwise keep it quiet for weeks.
 *
 * It seeds real state rather than forcing the helper on, so the selection rules
 * ([PlannerTaskSelector.findStuckTask]) are exercised too.
 */
@Service
@Profile("dev")
class DevTaskHelperFixtures(
    private val backlogTaskRepository: BacklogTaskRepository,
    private val userSettingsRepository: UserSettingsRepository,
    private val userSettingsService: UserSettingsService,
    private val boardService: BoardService,
    private val boardMembershipService: BoardMembershipService,
    private val boardCrypto: BoardCryptoService,
    private val aiAccessService: AiAccessService,
    private val plannerTaskSelector: PlannerTaskSelector,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(DevTaskHelperFixtures::class.java)

    // Not read-only: getOrCreate may insert the settings row on a fresh dev user.
    @Transactional
    fun status(userId: UUID): DevTaskHelperStatus {
        val settings = userSettingsService.getOrCreate(userId)
        val now = clock.instant()
        val zone = runCatching { ZoneId.of(settings.timeZone) }.getOrDefault(ZoneOffset.UTC)
        val today = LocalDate.ofInstant(now, zone)
        val boards = boardService.listBoardsForUser(userId)
        val boardNames = boards.associate { it.id to it.name }
        val allowedBoardIds = aiAccessService.aiAllowedBoardIds(userId)
        val cooldownCutoff = now.minus(StuckTaskHelper.TASK_COOLDOWN)
        val tasks = if (boards.isEmpty()) emptyList() else backlogTaskRepository
            .findAllByBoardIdInAndStatusOrderBySortKeyAsc(boards.map { it.id }, TaskStatus.TODO)
            .map { entity ->
                val boardId = requireNotNull(entity.boardId)
                val offeredAt = entity.helperOfferedAt
                DevTaskHelperTask(
                    id = requireNotNull(entity.id),
                    title = boardCrypto.decrypt(boardId, entity.title).orEmpty(),
                    boardName = boardNames[boardId].orEmpty(),
                    rescheduleCount = entity.rescheduleCount,
                    declineCount = entity.declineCount,
                    helperOfferedAt = offeredAt,
                    blockedBy = when {
                        boardId !in allowedBoardIds -> "board not AI-allowed"
                        entity.tutorial -> "tutorial task"
                        entity.hiddenFromAssistant -> "hidden from assistant"
                        entity.assigneeUserId != null && entity.assigneeUserId != userId -> "assigned to someone else"
                        entity.relevantFrom?.isAfter(today) == true -> "starts ${entity.relevantFrom}"
                        offeredAt != null && !offeredAt.isBefore(cooldownCutoff) -> "asked about recently (8-week cooldown)"
                        else -> null
                    },
                )
            }
        val lastOffered = userSettingsService.taskHelperLastOfferedAt(userId)
        return DevTaskHelperStatus(
            enabled = settings.taskHelperEnabled,
            lastOfferedAt = lastOffered,
            userCapUntil = lastOffered?.plus(StuckTaskHelper.USER_INTERVAL)?.takeIf { it.isAfter(now) },
            threshold = StuckTaskHelper.THRESHOLD,
            wouldPickTaskId = plannerTaskSelector
                .findStuckTask(userId, today, StuckTaskHelper.THRESHOLD, cooldownCutoff)?.id,
            tasks = tasks,
        )
    }

    /** Sets one of [taskId]'s counters to [count] and clears its cooldown, so the helper can pick it. */
    @Transactional
    fun makeStuck(userId: UUID, taskId: UUID, signal: StuckSignal, count: Int) {
        val task = backlogTaskRepository.findById(taskId).orElseThrow { NoSuchElementException("No task $taskId") }
        boardMembershipService.requireMember(userId, requireNotNull(task.boardId))
        when (signal) {
            StuckSignal.SLIPPED -> task.rescheduleCount = count
            StuckSignal.DECLINED -> task.declineCount = count
        }
        task.helperOfferedAt = null
        backlogTaskRepository.save(task)
        log.info("Dev: set task {} {} count to {}", taskId, signal, count)
    }

    /** Turns the helper on and clears the once-a-month cap and every per-task cooldown. */
    @Transactional
    fun reset(userId: UUID) {
        userSettingsService.getOrCreate(userId)
        val settings = userSettingsRepository.findById(userId).orElseThrow()
        settings.taskHelperEnabled = true
        settings.taskHelperLastOfferedAt = null
        userSettingsRepository.save(settings)
        val boardIds = boardService.listBoardsForUser(userId).map { it.id }
        if (boardIds.isNotEmpty()) {
            backlogTaskRepository.findAllByBoardIdInAndStatusOrderBySortKeyAsc(boardIds, TaskStatus.TODO)
                .filter { it.helperOfferedAt != null }
                .forEach {
                    it.helperOfferedAt = null
                    backlogTaskRepository.save(it)
                }
        }
        log.info("Dev: reset stuck-task helper cooldowns")
    }
}

data class DevTaskHelperStatus(
    val enabled: Boolean,
    val lastOfferedAt: Instant?,
    /** Set while the once-a-month cap keeps the helper quiet. */
    val userCapUntil: Instant?,
    val threshold: Int,
    /** The task the helper would ask about if a session started now (cap aside). */
    val wouldPickTaskId: UUID?,
    val tasks: List<DevTaskHelperTask>,
)

data class DevTaskHelperTask(
    val id: UUID,
    val title: String,
    val boardName: String,
    val rescheduleCount: Int,
    val declineCount: Int,
    val helperOfferedAt: Instant?,
    /** Why the helper can't pick this task, or null when it can (once a counter reaches the threshold). */
    val blockedBy: String?,
)
