package dev.itayp.tasker.planning

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty

/**
 * One item proposed by the quick-add sub-agent. The /add flow may capture a task, a one-off
 * calendar event, or a mix of both from a single free-text request (e.g. "parent-teacher
 * conference Wed 7pm + prepare questions beforehand" → one event + one task).
 */
sealed interface CapturedItem {
    /**
     * The board the user named for this item, as the model reported it (a `board_id`); null for the
     * capture's own board. Only ever an id the flow has checked once the draft has been validated.
     */
    val boardId: String?

    data class Task(val draft: TaskDraft) : CapturedItem {
        override val boardId: String? get() = draft.boardId
    }

    data class Event(val draft: EventDraft) : CapturedItem {
        override val boardId: String? get() = draft.boardId
    }
}

/**
 * AI-emitted event shape. Times are ISO-8601 strings with offset (e.g. `2026-07-15T19:30:00+03:00`)
 * because the model returns whatever the user implied in their local terms and we resolve to an
 * Instant at validation time using the user's configured timezone as a fallback when no offset is
 * supplied. [endIso] is optional — when omitted or earlier than [startIso], the flow defaults the
 * end to start + 60 minutes.
 */
data class EventDraft(
    val title: String,
    @JsonProperty("start") val startIso: String,
    @JsonProperty("end") val endIso: String? = null,
    val location: String? = null,
    val notes: String? = null,
    /** See [CapturedItem.boardId]. Left out of the JSON when null, so single-board drafts read as before. */
    @JsonProperty("board_id") @JsonInclude(JsonInclude.Include.NON_NULL) val boardId: String? = null,
)
