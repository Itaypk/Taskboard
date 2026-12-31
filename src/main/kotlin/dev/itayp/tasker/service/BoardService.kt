package dev.itayp.tasker.service

import dev.itayp.tasker.crypto.BoardCryptoService
import dev.itayp.tasker.jpa.BacklogTaskCategoryEntity
import dev.itayp.tasker.jpa.BacklogTaskEntity
import dev.itayp.tasker.jpa.BacklogTaskTagEntity
import dev.itayp.tasker.jpa.BoardEntity
import dev.itayp.tasker.jpa.BoardMembershipEntity
import dev.itayp.tasker.limits.UsageLimit
import dev.itayp.tasker.limits.UsageLimitService
import dev.itayp.tasker.model.BoardMascot
import dev.itayp.tasker.model.BoardRole
import dev.itayp.tasker.model.BoardSummary
import dev.itayp.tasker.model.TaskStatus
import dev.itayp.tasker.model.request.UpdateBoardRequest
import dev.itayp.tasker.planning.BacklogTaskChangeService
import dev.itayp.tasker.repository.BacklogTaskCategoryRepository
import dev.itayp.tasker.repository.BacklogTaskRepository
import dev.itayp.tasker.repository.BacklogTaskTagRepository
import dev.itayp.tasker.repository.BoardMembershipRepository
import dev.itayp.tasker.repository.BoardRepository
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ResponseStatus
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class BoardService(
    private val boardRepository: BoardRepository,
    private val boardMembershipRepository: BoardMembershipRepository,
    private val categoryRepository: BacklogTaskCategoryRepository,
    private val tagRepository: BacklogTaskTagRepository,
    private val backlogTaskRepository: BacklogTaskRepository,
    private val boardCrypto: BoardCryptoService,
    private val boardMembershipService: BoardMembershipService,
    private val taskChangeService: BacklogTaskChangeService,
    private val usageLimitService: UsageLimitService,
    private val jdbcTemplate: JdbcTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(BoardService::class.java)

    /**
     * Creates a board owned by [userId]: the board row, its DEK, an OWNER membership, and the
     * default category set (categories are board-owned). Returns the new board id.
     */
    @Transactional
    fun createBoardForOwner(userId: UUID, name: String): UUID {
        val boardId = createBareBoard(userId, name, BoardMascot.DEFAULT.id)
        UserService.DEFAULT_CATEGORIES.forEach { (label, color) ->
            categoryRepository.save(BacklogTaskCategoryEntity().apply {
                this.boardId = boardId
                this.label = label
                this.swatchId = color
            })
        }
        return boardId
    }

    /**
     * Creates the board row, its DEK, the encrypted name, an OWNER membership for [userId], and the
     * sync watermark row — no content (categories/tasks/tags). The board row is persisted before
     * [BoardCryptoService.ensureBoardKey] so the `board_data_key` FK is satisfied; the name is
     * encrypted only after the DEK exists. Shared by [createBoardForOwner] (which seeds the default
     * categories) and [duplicateBoard] (which seeds copied ones instead).
     */
    private fun createBareBoard(userId: UUID, name: String, mascot: String): UUID {
        val now = Instant.now(clock)
        val boardId = UUID.randomUUID()
        val board = boardRepository.save(BoardEntity().apply {
            this.id = boardId
            this.mascot = mascot
            this.createdAt = now
        })
        boardCrypto.ensureBoardKey(boardId)
        board.name = boardCrypto.encrypt(boardId, name)
        boardRepository.save(board)

        boardMembershipRepository.save(BoardMembershipEntity().apply {
            this.id = UUID.randomUUID()
            this.boardId = boardId
            this.userId = userId
            this.role = BoardRole.OWNER
            this.joinedAt = now
        })
        // Seed the sync watermark row up front. The first edits on a board often arrive in parallel
        // (the board settings modal saves every category/tag at once), and if the row didn't exist yet
        // each of them would try to insert it and all but one would fail on the primary key.
        taskChangeService.bumpWatermark(boardId)
        return boardId
    }

    /**
     * Creates a board owned by [userId] from a user-supplied name (validated/normalized), returning
     * its summary. The seed path ([createBoardForOwner]) is reused; the only addition is name
     * hygiene and a summary for the API/frontend.
     */
    @Transactional
    fun createBoard(userId: UUID, name: String): BoardSummary {
        val normalized = normalizeName(name)
        usageLimitService.requireRoomForBoards(userId)
        val boardId = createBoardForOwner(userId, normalized)
        val board = boardRepository.findById(boardId).orElseThrow()
        return BoardSummary(
            boardId, normalized, BoardRole.OWNER, board.createdAt!!,
            memberCount = 1, mascot = BoardMascot.normalize(board.mascot),
        )
    }

    /**
     * Creates a board owned by [userId] with no categories, for a caller that writes its own right
     * away (a task import). The board is unusable until it has one, so call this only inside the
     * transaction that adds them. Returns the board id.
     */
    @Transactional
    fun createBoardWithoutCategories(userId: UUID, name: String): UUID {
        usageLimitService.requireRoomForBoards(userId)
        return createBareBoard(userId, normalizeName(name), BoardMascot.DEFAULT.id)
    }

    /**
     * Copies [sourceBoardId]'s categories, tags, and tasks into a brand-new board owned solely by
     * [userId] — any member may duplicate (it doesn't touch the source), not just the owner. The
     * source board's other members, task assignees, and change-event history are deliberately not
     * carried over: the copy starts as a private, unshared board with its own fresh history. When
     * [resetTaskStatus] is true every copied task's status is reset to TODO regardless of its status
     * on the source board.
     */
    @Transactional
    fun duplicateBoard(userId: UUID, sourceBoardId: UUID, name: String, resetTaskStatus: Boolean): BoardSummary {
        boardMembershipService.requireMember(userId, sourceBoardId)
        val sourceBoard = boardRepository.findById(sourceBoardId)
            .orElseThrow { NoSuchElementException("Board $sourceBoardId not found") }
        val normalized = normalizeName(name)
        usageLimitService.requireRoomForBoards(userId)
        // The copy's categories, tags and total tasks are bounded by the source board's, which met the
        // same limits. Its open tasks may not be: resetting every status reopens done ones.
        val sourceTasks = backlogTaskRepository.findAllByBoardIdOrderBySortKeyAsc(sourceBoardId).filterNot { it.tutorial }
        val openCopies = if (resetTaskStatus) sourceTasks.size else sourceTasks.count { it.status == TaskStatus.TODO }
        usageLimitService.requireWithin(UsageLimit.OPEN_TASKS_PER_BOARD, openCopies)
        usageLimitService.requireRoomOnAccount(userId, openCopies)

        val newBoardId = createBareBoard(userId, normalized, BoardMascot.normalize(sourceBoard.mascot))
        val newBoard = boardRepository.findById(newBoardId).orElseThrow()
        // The copy holds the same tasks, so AI stays off it too until its owner decides otherwise.
        newBoard.aiEnabled = sourceBoard.aiEnabled
        newBoard.externalAiEnabled = sourceBoard.externalAiEnabled
        boardRepository.save(newBoard)

        val categoryIdMap = categoryRepository.findAllByBoardId(sourceBoardId).associate { source ->
            source.id to categoryRepository.save(BacklogTaskCategoryEntity().apply {
                this.boardId = newBoardId
                this.label = source.label
                this.swatchId = source.swatchId
            })
        }
        val tagIdMap = tagRepository.findAllByBoardId(sourceBoardId).associate { source ->
            source.id to tagRepository.save(BacklogTaskTagEntity().apply {
                this.boardId = newBoardId
                this.label = source.label
                this.colorId = source.colorId
                this.description = source.description
            })
        }

        val now = Instant.now(clock)
        // Seeded tutorial tasks teach the product; they aren't the user's own data, so exclude them
        // (mirrors AccountService/AccountImportService's treatment of tutorial tasks).
        sourceTasks.forEach { source ->
            val title = boardCrypto.decrypt(sourceBoardId, source.title) ?: ""
            val description = boardCrypto.decrypt(sourceBoardId, source.description)
            val status = if (resetTaskStatus) TaskStatus.TODO else source.status ?: TaskStatus.TODO
            backlogTaskRepository.save(BacklogTaskEntity().apply {
                this.boardId = newBoardId
                this.title = boardCrypto.encrypt(newBoardId, title)
                this.description = boardCrypto.encrypt(newBoardId, description)
                this.url = source.url
                this.priority = source.priority
                this.deadline = source.deadline
                this.estimatedMinutes = source.estimatedMinutes
                this.status = status
                this.category = categoryIdMap[source.category?.id]
                this.tags = source.tags.mapNotNull { tagIdMap[it.id] }.toMutableSet()
                this.sortKey = source.sortKey
                this.createdAt = now
                this.relevantFrom = source.relevantFrom
                // The rule is carried; recurrence_source_id isn't, since the original lives on the source board.
                this.recurrence = source.recurrence
                this.lastCompletedOn = source.lastCompletedOn
            })
        }
        // No per-task CREATED events: they're serialized into the next planning session's prompt (and
        // counted as "tasks created" in stats), and a big board would flood both. The planner already
        // lists every open task, copies included. The watermark row was seeded by createBareBoard.

        return BoardSummary(
            newBoardId, normalized, BoardRole.OWNER, newBoard.createdAt!!,
            memberCount = 1, mascot = BoardMascot.normalize(newBoard.mascot),
            aiEnabled = newBoard.aiEnabled, externalAiEnabled = newBoard.externalAiEnabled,
        )
    }

    /**
     * Updates a board the user **owns**; a null field in [request] is left as it is. The name is
     * re-encrypted under the board DEK, the mascot is cosmetic, and the two AI switches decide what
     * may read the board for every member ([dev.itayp.tasker.ai.access.AiAccessService]). Turning
     * either one on queues a notice for the other members, whose tasks it opens to AI.
     */
    @Transactional
    fun updateBoard(userId: UUID, boardId: UUID, request: UpdateBoardRequest): BoardSummary {
        val role = boardMembershipService.requireMember(userId, boardId)
        requireOwner(role)
        val board = boardRepository.findById(boardId)
            .orElseThrow { NoSuchElementException("Board $boardId not found") }
        if (request.name != null) board.name = boardCrypto.encrypt(boardId, normalizeName(request.name))
        if (request.mascot != null) board.mascot = BoardMascot.normalize(request.mascot)
        val aiEnabled = request.aiEnabled ?: board.aiEnabled
        val externalAiEnabled = request.externalAiEnabled ?: board.externalAiEnabled
        val turnedOn = (aiEnabled && !board.aiEnabled) || (externalAiEnabled && !board.externalAiEnabled)
        if (aiEnabled != board.aiEnabled || externalAiEnabled != board.externalAiEnabled) {
            log.info("Board {} AI access set to built-in={}, connected assistants={}", boardId, aiEnabled, externalAiEnabled)
        }
        board.aiEnabled = aiEnabled
        board.externalAiEnabled = externalAiEnabled
        boardRepository.save(board)
        if (turnedOn) boardMembershipRepository.raiseAiNotice(boardId, exceptUserId = userId)
        return BoardSummary(
            boardId, boardCrypto.decrypt(boardId, board.name) ?: "", role, board.createdAt!!,
            memberCount = boardMembershipRepository.countByBoardId(boardId).toInt(),
            mascot = BoardMascot.normalize(board.mascot),
            isDefault = boardMembershipService.resolveDefaultBoard(userId) == boardId,
            aiEnabled = aiEnabled,
            externalAiEnabled = externalAiEnabled,
        )
    }

    /** [userId] has seen that an owner turned AI on for [boardId]. */
    @Transactional
    fun dismissAiNotice(userId: UUID, boardId: UUID) {
        boardMembershipService.requireMember(userId, boardId)
        boardMembershipRepository.dismissAiNotice(boardId, userId)
    }

    /**
     * Deletes a board the user **owns**, with all its content (including the board's change feed and
     * watermark, which are board-keyed as of Phase 2). Refuses to delete the user's last board so
     * the ">= 1 board" invariant holds. The user's personal plans survive — the deletion mirrors the
     * board section of [AccountService.deleteUserData], kept in FK order via raw SQL.
     *
     * Phase 1 is single-member, so deleting clears the sole (OWNER) membership. Shared boards
     * (Phase 2) will instead transfer ownership rather than delete when other members remain.
     */
    @Transactional
    fun deleteBoard(userId: UUID, boardId: UUID) {
        val role = boardMembershipService.requireMember(userId, boardId)
        requireOwner(role)
        if (boardMembershipService.listBoardIds(userId).size <= 1) {
            throw LastBoardException()
        }
        jdbcTemplate.update(
            "DELETE FROM backlog_task_tags WHERE task_id IN (SELECT id FROM backlog_task WHERE board_id = ?)",
            boardId,
        )
        jdbcTemplate.update("DELETE FROM backlog_task WHERE board_id = ?", boardId)
        jdbcTemplate.update("DELETE FROM backlog_task_tag WHERE board_id = ?", boardId)
        jdbcTemplate.update("DELETE FROM backlog_task_category WHERE board_id = ?", boardId)
        // Change feed + watermark are board-keyed (Phase 2); they FK the board, so clear before it.
        jdbcTemplate.update("DELETE FROM backlog_task_change_event WHERE board_id = ?", boardId)
        jdbcTemplate.update("DELETE FROM board_activity WHERE board_id = ?", boardId)
        jdbcTemplate.update("DELETE FROM backlog_task_watermark WHERE board_id = ?", boardId)
        jdbcTemplate.update("DELETE FROM board_invitation WHERE board_id = ?", boardId)
        jdbcTemplate.update("DELETE FROM board_membership WHERE board_id = ?", boardId)
        jdbcTemplate.update("DELETE FROM board_data_key WHERE board_id = ?", boardId)
        jdbcTemplate.update("DELETE FROM board WHERE id = ?", boardId)
    }

    /**
     * The user's boards, default board first, then oldest membership first. That ordering is
     * load-bearing: channel-less task writes land on the first entry (see `docs/BOARD-MODEL.md`), and the frontend picks it as the initially active board.
     */
    @Transactional(readOnly = true)
    fun listBoardsForUser(userId: UUID): List<BoardSummary> {
        val memberships = boardMembershipRepository.findAllByUserId(userId)
            .sortedWith(BoardMembershipService.DEFAULT_FIRST)
        val defaultBoardId = memberships.firstOrNull()?.boardId
        val boardsById = boardRepository.findAllById(memberships.mapNotNull { it.boardId }).associateBy { it.id }
        return memberships.mapNotNull { membership ->
            val board = boardsById[membership.boardId] ?: return@mapNotNull null
            BoardSummary(
                id = board.id!!,
                name = boardCrypto.decrypt(board.id!!, board.name) ?: "",
                role = membership.role!!,
                createdAt = board.createdAt!!,
                memberCount = boardMembershipRepository.countByBoardId(board.id!!).toInt(),
                mascot = BoardMascot.normalize(board.mascot),
                isDefault = board.id == defaultBoardId,
                aiEnabled = board.aiEnabled,
                externalAiEnabled = board.externalAiEnabled,
                aiNotice = membership.aiNotice && (board.aiEnabled || board.externalAiEnabled),
            )
        }
    }

    private fun requireOwner(role: BoardRole) {
        if (role != BoardRole.OWNER) throw BoardOwnerRequiredException()
    }

    private fun normalizeName(name: String): String {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Board name must not be blank" }
        require(trimmed.length <= MAX_BOARD_NAME_LENGTH) { "Board name must be at most $MAX_BOARD_NAME_LENGTH characters" }
        return trimmed
    }

    companion object {
        /** Name of the board auto-created for a new account. English-only; not user-facing in Phase 0. */
        const val DEFAULT_BOARD_NAME = "My tasks"
        const val MAX_BOARD_NAME_LENGTH = 60
    }
}

/** Thrown when a non-owner attempts an owner-only board action (rename/delete). Maps to HTTP 403. */
@ResponseStatus(HttpStatus.FORBIDDEN)
class BoardOwnerRequiredException : RuntimeException("Only the board owner may perform this action")

/** Thrown when deleting a board would leave the user with none. Maps to HTTP 409. */
@ResponseStatus(HttpStatus.CONFLICT)
class LastBoardException : RuntimeException("Cannot delete your last board")
