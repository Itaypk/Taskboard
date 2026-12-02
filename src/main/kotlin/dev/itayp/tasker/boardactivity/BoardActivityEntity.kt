package dev.itayp.tasker.boardactivity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.UuidGenerator
import java.time.Instant
import java.util.UUID

/** What `backlog_task_change_event` deliberately leaves out (#427). */
enum class BoardActivityType {
    /** The assignee changed; see the previous/new assignee columns. */
    ASSIGNEE_CHANGED,

    /** The title, description, deadline or priority changed (ticking checklist items alone isn't an edit). */
    EDITED,

    /** Checklist items were ticked; [BoardActivityEntity.itemCount] is ticked minus unticked. */
    SUBTASKS_DONE,

    /** Checklist items were added; [BoardActivityEntity.itemCount] is added minus removed. */
    SUBTASKS_ADDED,
}

/**
 * One assignment change, edit or checklist change on a board, for the daily digest's "On your shared boards" section.
 * Ids, a type and a timestamp only: titles come from the live task when the digest is composed.
 */
@Entity
@Table(name = "board_activity")
class BoardActivityEntity {
    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    var id: UUID? = null

    @Column(name = "board_id", nullable = false)
    var boardId: UUID? = null

    @Column(name = "task_id", nullable = false)
    var taskId: UUID? = null

    /** Null once the actor's account is deleted. */
    @Column(name = "actor_user_id")
    var actorUserId: UUID? = null

    @Column(name = "activity_type", nullable = false)
    @Enumerated(EnumType.STRING)
    var activityType: BoardActivityType? = null

    @Column(name = "previous_assignee_user_id")
    var previousAssigneeUserId: UUID? = null

    @Column(name = "new_assignee_user_id")
    var newAssigneeUserId: UUID? = null

    /** The SUBTASKS_* types only: a net count, never zero. */
    @Column(name = "item_count")
    var itemCount: Int? = null

    @Column(name = "occurred_at", nullable = false)
    var occurredAt: Instant? = null
}
