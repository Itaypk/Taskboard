package dev.itayp.tasker.notification.digest

import dev.itayp.tasker.boardactivity.BoardActivityEntity
import dev.itayp.tasker.boardactivity.BoardActivityRepository
import dev.itayp.tasker.boardactivity.BoardActivityType
import dev.itayp.tasker.crypto.noopBoardCryptoService
import dev.itayp.tasker.model.BoardRole
import dev.itayp.tasker.model.BoardSummary
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.planning.BacklogTaskChangeEventEntity
import dev.itayp.tasker.planning.BacklogTaskChangeEventRepository
import dev.itayp.tasker.planning.BacklogTaskChangeType
import dev.itayp.tasker.service.BacklogTaskService
import dev.itayp.tasker.service.BoardService
import dev.itayp.tasker.service.MemberDisplayNameResolver
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BoardChangesComposerTest {

    private val boardService: BoardService = mock()
    private val changeEvents: BacklogTaskChangeEventRepository = mock()
    private val activity: BoardActivityRepository = mock()
    private val backlogTaskService: BacklogTaskService = mock()
    private val displayNames: MemberDisplayNameResolver = mock()
    private val composer = BoardChangesComposer(
        boardService, changeEvents, activity, backlogTaskService, noopBoardCryptoService(), displayNames,
    )

    private val me = UUID.randomUUID()
    private val dana = UUID.randomUUID()
    private val sam = UUID.randomUUID()
    private val shared = UUID.randomUUID()
    private val solo = UUID.randomUUID()
    private val since = Instant.parse("2026-10-04T05:00:00Z")
    private var clock = since

    private val events = mutableListOf<BacklogTaskChangeEventEntity>()
    private val activities = mutableListOf<BoardActivityEntity>()
    private val live = mutableListOf<dev.itayp.tasker.model.BacklogTask>()

    @BeforeEach
    fun setUp() {
        whenever(boardService.listBoardsForUser(me)).thenReturn(listOf(
            BoardSummary(solo, "Mine", BoardRole.OWNER, since, memberCount = 1),
            BoardSummary(shared, "Home", BoardRole.MEMBER, since, memberCount = 2),
        ))
        whenever(changeEvents.findAllByBoardIdInAndOccurredAtGreaterThanEqualOrderByOccurredAtAsc(listOf(shared), since))
            .thenAnswer { events.toList() }
        whenever(activity.findAllByBoardIdInAndOccurredAtGreaterThanEqualOrderByOccurredAtAsc(listOf(shared), since))
            .thenAnswer { activities.toList() }
        whenever(backlogTaskService.findTasksAcrossBoards(any(), any())).thenAnswer { live.toList() }
        whenever(displayNames.resolve(any())).thenReturn(mapOf(dana to "Dana", sam to "Sam"))
    }

    private fun task(title: String, status: TaskStatus = TaskStatus.TODO) =
        digestTask(title, status = status).copy(boardId = shared).also { live += it }

    private fun event(taskId: UUID, actor: UUID?, type: BacklogTaskChangeType, from: TaskStatus? = null, to: TaskStatus? = null, title: String = "") {
        events += BacklogTaskChangeEventEntity().apply {
            boardId = shared; this.taskId = taskId; actorUserId = actor; changeType = type
            previousStatus = from; newStatus = to; taskTitleSnapshot = title.toByteArray(); occurredAt = tick()
        }
    }

    private fun assign(taskId: UUID, actor: UUID, from: UUID?, to: UUID?) {
        activities += BoardActivityEntity().apply {
            boardId = shared; this.taskId = taskId; actorUserId = actor; activityType = BoardActivityType.ASSIGNEE_CHANGED
            previousAssigneeUserId = from; newAssigneeUserId = to; occurredAt = tick()
        }
    }

    private fun edit(taskId: UUID, actor: UUID) {
        activities += BoardActivityEntity().apply {
            boardId = shared; this.taskId = taskId; actorUserId = actor; activityType = BoardActivityType.EDITED; occurredAt = tick()
        }
    }

    private fun subtasks(taskId: UUID, actor: UUID, type: BoardActivityType, count: Int) {
        activities += BoardActivityEntity().apply {
            boardId = shared; this.taskId = taskId; actorUserId = actor; activityType = type; itemCount = count; occurredAt = tick()
        }
    }

    private fun tick(): Instant = clock.also { clock = clock.plusSeconds(60) }

    private fun lines(includeEdits: Boolean = true) =
        composer.compose(me, since, includeEdits).flatMap { b -> b.changes.map { "${it.kind} ${it.title} ${it.actorName} ${it.assigneeName}" } }

    @Test
    fun `lists others' net changes in order, and never the recipient's own`() {
        val added = task("Buy milk")
        event(added.id, dana, BacklogTaskChangeType.CREATED, to = TaskStatus.TODO)
        val done = task("Pay bills", TaskStatus.DONE)
        event(done.id, sam, BacklogTaskChangeType.STATUS_CHANGED, TaskStatus.TODO, TaskStatus.DONE)
        val mine = task("My own")
        event(mine.id, me, BacklogTaskChangeType.CREATED, to = TaskStatus.TODO)
        event(UUID.randomUUID(), dana, BacklogTaskChangeType.DELETED, from = TaskStatus.TODO, title = "Old plan")
        val archived = task("Shelved", TaskStatus.ARCHIVED)
        event(archived.id, dana, BacklogTaskChangeType.STATUS_CHANGED, TaskStatus.TODO, TaskStatus.ARCHIVED, title = "Shelved")

        assertEquals(
            listOf("ADDED Buy milk Dana null", "COMPLETED Pay bills Sam null", "REMOVED Old plan Dana null", "REMOVED Shelved Dana null"),
            lines(),
        )
    }

    @Test
    fun `done then archived is still a completion, and a reopen after a completion is a reopen`() {
        val t = task("Laundry", TaskStatus.ARCHIVED)
        event(t.id, dana, BacklogTaskChangeType.STATUS_CHANGED, TaskStatus.TODO, TaskStatus.DONE)
        event(t.id, dana, BacklogTaskChangeType.STATUS_CHANGED, TaskStatus.DONE, TaskStatus.ARCHIVED)
        val r = task("Taxes")
        event(r.id, dana, BacklogTaskChangeType.STATUS_CHANGED, TaskStatus.TODO, TaskStatus.DONE)
        event(r.id, sam, BacklogTaskChangeType.STATUS_CHANGED, TaskStatus.DONE, TaskStatus.TODO)

        assertEquals(listOf("COMPLETED Laundry Dana null", "REOPENED Taxes Sam null"), lines())
    }

    @Test
    fun `assignment nets out over the window`() {
        val toMe = task("Call plumber")
        assign(toMe.id, dana, null, me)
        val bounced = task("Bounced")
        assign(bounced.id, dana, me, null)
        assign(bounced.id, dana, null, me)
        val away = task("Away")
        assign(away.id, dana, me, null)
        assign(away.id, sam, null, sam)
        val dropped = task("Dropped")
        assign(dropped.id, sam, me, null)
        val selfClaimed = task("Self claimed")
        assign(selfClaimed.id, me, null, me)
        val claimedThenTaken = task("Claimed then taken")
        assign(claimedThenTaken.id, me, null, me)
        assign(claimedThenTaken.id, dana, me, dana)

        assertEquals(
            listOf(
                "ASSIGNED_YOU Call plumber Dana null",
                "REASSIGNED Away Dana Sam",
                "UNASSIGNED_YOU Dropped Sam null",
                "REASSIGNED Claimed then taken Dana Dana",
            ),
            lines(),
        )
    }

    @Test
    fun `a task gets one line for its most important change, and edits follow the setting`() {
        val t = task("Groceries", TaskStatus.DONE)
        edit(t.id, dana)
        assign(t.id, dana, null, me)
        event(t.id, sam, BacklogTaskChangeType.STATUS_CHANGED, TaskStatus.TODO, TaskStatus.DONE)
        val edited = task("Edited only")
        edit(edited.id, sam)

        assertEquals(listOf("COMPLETED Groceries Sam null", "EDITED Edited only Sam null"), lines())
        assertEquals(listOf("COMPLETED Groceries Sam null"), lines(includeEdits = false))
    }

    @Test
    fun `tasks that moved away or are tutorial tasks are left out`() {
        val moved = digestTask("Moved").also { live += it } // live on another board
        assign(moved.id, dana, null, me)
        val tutorial = digestTask("Tutorial", tutorial = true).copy(boardId = shared).also { live += it }
        event(tutorial.id, dana, BacklogTaskChangeType.CREATED, to = TaskStatus.TODO)

        assertEquals(emptyList(), lines())
    }

    @Test
    fun `no shared boards means nothing is read`() {
        whenever(boardService.listBoardsForUser(me)).thenReturn(listOf(BoardSummary(solo, "Mine", BoardRole.OWNER, since)))

        assertEquals(emptyList(), composer.compose(me, since, includeEdits = true))
        verify(changeEvents, never()).findAllByBoardIdInAndOccurredAtGreaterThanEqualOrderByOccurredAtAsc(any(), any())
    }

    @Test
    fun `sub-task changes net out per kind, ignore the recipient's own, and show the live progress`() {
        val ticked = digestTask("Groceries").copy(boardId = shared, description = "- [x] milk\n- [x] eggs\n- [ ] jam").also { live += it }
        subtasks(ticked.id, dana, BoardActivityType.SUBTASKS_DONE, 3)
        subtasks(ticked.id, sam, BoardActivityType.SUBTASKS_DONE, -1)
        subtasks(ticked.id, me, BoardActivityType.SUBTASKS_DONE, 5)
        edit(ticked.id, sam)
        val undone = task("Undone")
        subtasks(undone.id, dana, BoardActivityType.SUBTASKS_DONE, 1)
        subtasks(undone.id, sam, BoardActivityType.SUBTASKS_DONE, -1)
        val added = task("Added")
        subtasks(added.id, sam, BoardActivityType.SUBTASKS_ADDED, 2)

        val changes = composer.compose(me, since, includeEdits = false).single().changes
        assertEquals(
            listOf(
                BoardChange(BoardChange.Kind.SUBTASKS_DONE, "Groceries", "Dana", subtasks = BoardChange.Subtasks(2, 2, 3)),
                BoardChange(BoardChange.Kind.SUBTASKS_ADDED, "Added", "Sam", subtasks = BoardChange.Subtasks(2, 0, 0)),
            ),
            changes,
        )
        assertTrue(changes.all { it.isNews })
    }
}
