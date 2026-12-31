package dev.itayp.tasker.ai.access

import dev.itayp.tasker.ai.AiProperties
import dev.itayp.tasker.ai.usage.AiUsageEventRepository
import dev.itayp.tasker.jpa.BoardEntity
import dev.itayp.tasker.repository.BoardMembershipRepository
import dev.itayp.tasker.repository.BoardRepository
import dev.itayp.tasker.repository.UserSettingsRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.ResponseStatus
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Central authority for "is this user/board allowed to use AI right now?". Everything here is
 * about the app's own AI unless its name says external: assistants a user connects over MCP have
 * their own opt-out (`external_ai_enabled`), since trusting one says nothing about the other.
 * Two independent gates flow through here:
 *   - the per-user opt-out (`ai_enabled`) — a hard binary toggle the user controls in settings;
 *   - the per-tier rolling-window token budget (`ai_tier`) — currently STANDARD for everyone,
 *     enforced by the [dev.itayp.nescioquid.openrouter.AiCallGate].
 *
 * What AI may read of a board is up to the board's owners, with the same two switches on the board
 * itself (`board.ai_enabled`, `board.external_ai_enabled`). So AI reads a board for a user when both
 * that user's own setting and the board's switch allow it; no other member's setting matters.
 * [aiAllowedBoardIds] checks both. [isAiEnabledForBoard] and [requireAiEnabledForBoard] check the
 * board only, for callers whose user-level check happens elsewhere: the per-call gate covers the
 * user's toggle and tier, never the board.
 *
 * A third, independent gate is the tier grant itself (`ai_tier` = [AiTier.NONE] vs. a tier that
 * [AiTier.grantsAccess]). Every new account is granted access at registration: a claimed (real)
 * account gets [AiTier.STANDARD] while the operator-configured cap on granted users has headroom,
 * and falls back to [AiTier.DEMO]'s smaller budget past it; unclaimed/demo accounts always start
 * on [AiTier.DEMO] outright, bypassing the cap entirely — they're the product's own funnel and
 * must never hit it (see `UserSettingsService.initializeForNewUser`). [AiTier.NONE] is therefore
 * not reachable from registration today — it remains only as a manual admin lever.
 */
@Service
class AiAccessService(
    private val userSettingsRepository: UserSettingsRepository,
    private val boardMembershipRepository: BoardMembershipRepository,
    private val boardRepository: BoardRepository,
    private val usageRepository: AiUsageEventRepository,
    private val aiProperties: AiProperties,
    private val clock: Clock,
) {

    fun isAiEnabledForUser(userId: UUID): Boolean =
        userSettingsRepository.findById(userId).map { it.aiEnabled }.orElse(true)

    /** Whether assistants [userId] connected may use the account. The tier plays no part: they bring their own model. */
    fun isExternalAiEnabledForUser(userId: UUID): Boolean =
        userSettingsRepository.findById(userId).map { it.externalAiEnabled }.orElse(true)

    fun tierFor(userId: UUID): AiTier =
        AiTier.fromName(userSettingsRepository.findById(userId).map { it.aiTier }.orElse(null))

    /** Whether [boardId]'s owners let the app's own AI read it. Says nothing about the acting user's setting. */
    fun isAiEnabledForBoard(boardId: UUID): Boolean =
        boardRepository.findById(boardId).map { it.aiEnabled }.orElse(false)

    /**
     * The boards the app's own AI may read for [userId]: none while their own setting is off, else
     * those of their boards whose owners allow it. Drives the "only suggest tasks from
     * non-restricted boards" rule in the planner and the LLM's `create_task` choices.
     */
    fun aiAllowedBoardIds(userId: UUID): Set<UUID> =
        if (isAiEnabledForUser(userId)) boardsAllowing(userId) { it.aiEnabled } else emptySet()

    /** The same for the assistants [userId] connected. */
    fun externalAiAllowedBoardIds(userId: UUID): Set<UUID> =
        if (isExternalAiEnabledForUser(userId)) boardsAllowing(userId) { it.externalAiEnabled } else emptySet()

    private fun boardsAllowing(userId: UUID, allows: (BoardEntity) -> Boolean): Set<UUID> {
        val boardIds = boardMembershipRepository.findAllByUserId(userId).mapNotNull { it.boardId }
        return boardRepository.findAllById(boardIds).filter(allows).mapNotNullTo(mutableSetOf()) { it.id }
    }

    /**
     * Composite "can this user use AI right now?" — true iff the instance has an AI provider, the
     * user themselves are opted in, their tier grants access, AND they have at least one board where
     * AI is allowed. Used by the web planning entry and the Telegram dispatcher to disable AI
     * affordances when there's nothing to plan against.
     */
    fun isAiAvailableForUser(userId: UUID): Boolean =
        aiProperties.enabled && isAiEnabledForUser(userId) && tierFor(userId).grantsAccess && aiAllowedBoardIds(userId).isNotEmpty()

    /** Throws [AiDisabledException] when the caller has flipped AI off in their settings. */
    fun requireAiEnabledForUser(userId: UUID) {
        if (!isAiEnabledForUser(userId)) {
            throw AiDisabledException("User $userId has AI disabled")
        }
    }

    /**
     * Throws [AiDisabledException] when [boardId]'s owners turned AI off for it. Use this at every
     * AI entry point that works on one board — the per-user gate is *not* a substitute, since it
     * knows nothing about boards.
     */
    fun requireAiEnabledForBoard(boardId: UUID) {
        if (!isAiEnabledForBoard(boardId)) {
            throw AiDisabledException("Board $boardId has AI disabled")
        }
    }

    /**
     * Throws [AiTierNotGrantedException] when the caller's tier ([AiTier.NONE]) doesn't grant
     * access at all — distinct from [AiUsageLimitExceededException], which means "has a budget but
     * spent it", so the frontend/Telegram can show the right message for each case.
     */
    fun requireAiTierGranted(userId: UUID) {
        if (!tierFor(userId).grantsAccess) {
            throw AiTierNotGrantedException(userId)
        }
    }

    /**
     * Throws [AiUsageLimitExceededException] if the user has consumed at least the tier's monthly
     * token budget over the trailing 30 days. UNLIMITED tiers always pass.
     */
    fun requireWithinTierLimit(userId: UUID) {
        val limit = tierFor(userId).monthlyTokenLimit ?: return
        val since = clock.instant().minus(Duration.ofDays(WINDOW_DAYS))
        val used = usageRepository.sumTotalTokensByUserIdSince(userId, since)
        if (used >= limit) {
            throw AiUsageLimitExceededException(userId, used, limit)
        }
    }

    /**
     * Snapshot of the user's tier and how much of its rolling-window budget they've spent — drives
     * the usage meter in settings. [AiUsageSummary.limitTokens] is null for UNLIMITED tiers.
     */
    fun usageSummaryFor(userId: UUID): AiUsageSummary {
        val tier = tierFor(userId)
        // Ungranted tiers have nothing to meter — skip the usage query rather than reporting a
        // meaningless "0 used of 0" budget.
        val used = if (tier.grantsAccess) {
            val since = clock.instant().minus(Duration.ofDays(WINDOW_DAYS))
            usageRepository.sumTotalTokensByUserIdSince(userId, since)
        } else {
            0L
        }
        return AiUsageSummary(
            tier = tier.tierName,
            usedTokens = used,
            limitTokens = tier.monthlyTokenLimit,
            windowDays = WINDOW_DAYS.toInt(),
            grantsAccess = tier.grantsAccess,
        )
    }

    private companion object {
        const val WINDOW_DAYS = 30L
    }
}

data class AiUsageSummary(
    val tier: String,
    val usedTokens: Long,
    val limitTokens: Long?,
    val windowDays: Int,
    /** Authoritative "does this tier grant AI access at all" bit — mirrors [AiTier.grantsAccess]
     * so the frontend doesn't have to re-derive it from the tier name string. */
    val grantsAccess: Boolean = true,
)

@ResponseStatus(HttpStatus.FORBIDDEN)
class AiDisabledException(message: String) : RuntimeException(message)

@ResponseStatus(HttpStatus.FORBIDDEN)
class AiTierNotGrantedException(val userId: UUID) : RuntimeException("User $userId has no AI tier granted")

@ResponseStatus(HttpStatus.TOO_MANY_REQUESTS)
class AiUsageLimitExceededException(
    val userId: UUID,
    val usedTokens: Long,
    val limitTokens: Long,
) : RuntimeException("User $userId exceeded AI tier limit: $usedTokens/$limitTokens tokens in the last 30 days")
