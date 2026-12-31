package dev.itayp.tasker.model

import java.time.Instant
import java.util.UUID

/** A board as seen by one of its members: decrypted name plus that member's role. */
data class BoardSummary(
    val id: UUID,
    val name: String,
    val role: BoardRole,
    val createdAt: Instant,
    /** How many members the board has; > 1 means it's shared (drives the switcher badge). */
    val memberCount: Int = 1,
    /** Cosmetic mascot id (see [BoardMascot]); always a canonical id, never null. */
    val mascot: String = BoardMascot.DEFAULT.id,
    /** Whether this is the member's default board, where tasks that don't name a board land. */
    val isDefault: Boolean = false,
    /** Whether the app's own AI may read the board. Its owners decide; see [dev.itayp.tasker.ai.access.AiAccessService]. */
    val aiEnabled: Boolean = true,
    /** The same for assistants that members connect over MCP. */
    val externalAiEnabled: Boolean = true,
    /** An owner turned AI on and this member hasn't dismissed the notice yet. */
    val aiNotice: Boolean = false,
)

/** One member of a board, with a server-resolved display name (see [dev.itayp.tasker.service.MemberDisplayNameResolver]). */
data class BoardMember(
    val userId: UUID,
    val role: BoardRole,
    val joinedAt: Instant,
    val displayName: String,
)
