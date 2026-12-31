package dev.itayp.tasker.mcp

import dev.itayp.tasker.external.ExternalBoardOperations
import dev.itayp.tasker.external.ExternalCreateTaskRequest
import dev.itayp.tasker.external.ExternalPlanOperations
import dev.itayp.tasker.external.ExternalSubmitPlanRequest
import dev.itayp.tasker.external.ExternalTaskOperations
import dev.itayp.tasker.external.ExternalUpdateTaskRequest
import dev.itayp.tasker.mcp.McpSchemas.array
import dev.itayp.tasker.mcp.McpSchemas.boolean
import dev.itayp.tasker.mcp.McpSchemas.integer
import dev.itayp.tasker.mcp.McpSchemas.nested
import dev.itayp.tasker.mcp.McpSchemas.obj
import dev.itayp.tasker.mcp.McpSchemas.string
import dev.itayp.tasker.model.RecurrenceKind
import org.springframework.stereotype.Component

/**
 * The MCP tools: one per external API endpoint, each a shell over the same operation the REST
 * controller calls, so validation, access checks and error wording are shared. What a tool adds is
 * its schema and description, written for a model to read.
 */
@Component
class BacklogMcpTools(
    private val boards: ExternalBoardOperations,
    private val tasks: ExternalTaskOperations,
    private val plans: ExternalPlanOperations,
) {

    val all: List<McpTool> = listOf(
        read(
            "get_profile", "Get profile",
            "Who the token acts as: display name, time zone, preferred language, default board and " +
                "the token's scope (read, write or plan). Call it first: resolve relative dates " +
                "(\"tomorrow\", \"next Friday\") in this time zone, not your own.",
            obj(emptyMap()),
            McpOutputSchemas.component("Me"),
        ) { caller, _ -> boards.me(caller.userId, caller.authorities) },

        read(
            "list_boards", "List boards",
            "The user's boards. The first is the default that create_task uses when no board is named. " +
                "Only needed when the user names a specific board. Boards whose owner turned connected " +
                "assistants off are left out.",
            obj(emptyMap()),
            McpOutputSchemas.listOf("boards", "Board", "The user's boards, the default first."),
        ) { caller, _ -> mapOf("boards" to boards.listBoards(caller.userId, caller.readable)) },

        read(
            "list_categories", "List categories",
            "Task categories (a board's columns), across every board unless 'board' narrows it. Each carries its boardId.",
            obj(mapOf("board" to string("Board id to narrow to."))),
            McpOutputSchemas.listOf("categories", "Category", "Categories, each with its board."),
        ) { caller, args -> mapOf("categories" to boards.listCategories(caller.userId, args.string("board"), caller.readable)) },

        read(
            "list_tags", "List tags",
            "Tags, across every board unless 'board' narrows it. Each carries its boardId: tags belong to one board, so " +
                "the same label can appear once per board.",
            obj(mapOf("board" to string("Board id to narrow to."))),
            McpOutputSchemas.listOf("tags", "BoardTag", "Tags, each with its board."),
        ) { caller, args -> mapOf("tags" to boards.listTags(caller.userId, args.string("board"), caller.readable)) },

        read(
            "search_tasks", "Search tasks",
            "List or search tasks across every board the user belongs to. With no arguments: open " +
                "(todo) tasks, without those dated for later. If the result says truncated, narrow " +
                "the query rather than paging through everything. Tasks the user hid from assistants " +
                "are left out unless includeHidden is true; only set it if the user asks.",
            obj(
                mapOf(
                    "q" to string("Case-insensitive text to find in the title or description."),
                    "status" to array(
                        "Statuses to include. Default [\"todo\"]. \"all\" means everything except archived.",
                        string("A status.", enum = ExternalTaskOperations.STATUS_VALUES),
                    ),
                    "priority" to array("Priorities to include.", string("A priority.", enum = PRIORITIES)),
                    "tag" to string("Exact tag label, case-insensitive."),
                    "board" to string("Board id to narrow to."),
                    "includeHidden" to boolean("Include tasks the user hid from assistants. Only when the user asks."),
                    "limit" to integer("Page size, default ${ExternalTaskOperations.DEFAULT_LIMIT}.", 1, ExternalTaskOperations.MAX_LIMIT),
                    "offset" to integer("Tasks to skip.", minimum = 0),
                ),
            ),
            McpOutputSchemas.component("TaskList"),
        ) { caller, args ->
            tasks.listTasks(
                caller.userId,
                ExternalTaskOperations.TaskQuery(
                    board = args.string("board"),
                    statuses = args.stringList("status"),
                    q = args.string("q"),
                    tag = args.string("tag"),
                    priorities = args.stringList("priority"),
                    includeHidden = args.boolean("includeHidden") ?: false,
                    limit = args.int("limit") ?: ExternalTaskOperations.DEFAULT_LIMIT,
                    offset = args.int("offset") ?: 0,
                ),
                caller.readable,
            )
        },

        read(
            "get_task", "Get task",
            "One task by id, with its version (pass it to update_task as expectedVersion when your " +
                "change builds on what you read).",
            obj(
                mapOf(
                    "taskId" to string("The task's id."),
                    "includeHidden" to boolean("Allow a task the user hid from assistants. Only when the user asks."),
                ),
                required = listOf("taskId"),
            ),
            McpOutputSchemas.component("Task"),
        ) { caller, args ->
            tasks.getTask(caller.userId, args.uuid("taskId"), args.boolean("includeHidden") ?: false, caller.readable)
        },

        McpTool(
            name = "create_task", title = "Create task",
            description = "Add a task. Only title is required: it lands on the default board in that board's " +
                "first category unless boardId or categoryId says otherwise. Search first when the " +
                "user's phrasing suggests the task may already exist. Dates are YYYY-MM-DD in the " +
                "user's time zone.",
            inputSchema = obj(
                TASK_FIELDS + mapOf(
                    "boardId" to string("Board id; default board when omitted."),
                    "categoryId" to string("Category id on the task's board; the board's first category when omitted."),
                ),
                required = listOf("title"),
            ),
            outputSchema = McpOutputSchemas.component("Task"),
            scope = McpToolScope.WRITE, readOnly = false, destructive = false, idempotent = false, openWorld = false,
        ) { caller, args -> tasks.createTask(caller.userId, args.bind(ExternalCreateTaskRequest::class.java), caller.readable) },

        McpTool(
            name = "update_task", title = "Update task",
            description = "Change some of a task's fields. Fields you leave out stay as they are; a null " +
                "also means unchanged, so to remove a value name it in 'clear'. 'tags' replaces the " +
                "whole list. To mark a task done use complete_task instead. When your change builds " +
                "on what you read (rewriting the description, ticking a checklist item), pass the " +
                "version you read as expectedVersion: if the task changed since, nothing is saved " +
                "and you should read it again and redo the change.",
            inputSchema = obj(
                TASK_FIELDS + mapOf(
                    "taskId" to string("The task's id."),
                    "status" to string("New status. Prefer complete_task or archive_task.", enum = listOf("todo", "done", "archived")),
                    "clear" to array(
                        "Fields to unset.",
                        string("A field name.", enum = ExternalUpdateTaskRequest.CLEARABLE_FIELDS.sorted()),
                    ),
                    "expectedVersion" to integer("The task's version as you read it. The update is refused if it has changed since.", minimum = 0),
                ),
                required = listOf("taskId"),
            ),
            outputSchema = McpOutputSchemas.component("Task"),
            scope = McpToolScope.WRITE, readOnly = false, destructive = true, idempotent = false, openWorld = false,
        ) { caller, args ->
            tasks.updateTask(
                caller.userId,
                args.uuid("taskId"),
                args.long("expectedVersion"),
                args.bind(ExternalUpdateTaskRequest::class.java, "taskId", "expectedVersion"),
                caller.readable,
            )
        },

        McpTool(
            name = "complete_task", title = "Complete task",
            description = "Mark a task done, with the same side effects as in the app (a recurring task " +
                "schedules its next occurrence). Idempotent. Check with the user before completing " +
                "several tasks at once.",
            inputSchema = obj(mapOf("taskId" to string("The task's id.")), required = listOf("taskId")),
            outputSchema = McpOutputSchemas.component("Task"),
            scope = McpToolScope.WRITE, readOnly = false, destructive = true, idempotent = true, openWorld = false,
        ) { caller, args -> tasks.completeTask(caller.userId, args.uuid("taskId"), caller.readable) },

        McpTool(
            name = "archive_task", title = "Archive task",
            description = "Archive a task: the reversible way to remove it. There is no delete; if the user " +
                "wants a task gone for good, they do that in the app. Check with the user before " +
                "archiving several tasks at once.",
            inputSchema = obj(mapOf("taskId" to string("The task's id.")), required = listOf("taskId")),
            outputSchema = McpOutputSchemas.component("Task"),
            scope = McpToolScope.WRITE, readOnly = false, destructive = true, idempotent = true, openWorld = false,
        ) { caller, args -> tasks.archiveTask(caller.userId, args.uuid("taskId"), caller.readable) },

        McpTool(
            name = "get_week_plan", title = "Get week plan",
            description = "A week's plan (null if the week was never planned), its one-off events, the week's " +
                "bounds, the user's time zone, and calendarDelivery (email: invitations, feed: " +
                "calendar subscription, none: the plan stays in the app). restrictedTasksOmitted counts planned " +
                "tasks you aren't shown because their board's owner turned connected assistants off: their time " +
                "is taken too, so say so when you plan around the week.",
            inputSchema = obj(
                mapOf(
                    "week" to string("'current', 'next', or the week's first day as YYYY-MM-DD."),
                    "includeHidden" to boolean("Show planned tasks the user hid from assistants. Only when the user asks."),
                ),
                required = listOf("week"),
            ),
            outputSchema = McpOutputSchemas.component("WeekPlan"),
            scope = McpToolScope.READ, readOnly = true, destructive = false, idempotent = true, openWorld = false,
        ) { caller, args ->
            plans.getWeek(caller.userId, args.requiredString("week"), args.boolean("includeHidden") ?: false, caller.readable)
        },

        McpTool(
            name = "submit_week_plan", title = "Submit week plan",
            description = "Replace a week's plan with this one and deliver it to the user's calendar. You do " +
                "the planning with the user; agree on the whole plan and get their OK before calling " +
                "this, because it sends calendar invitations. A planned task you leave out comes off " +
                "the plan and its invitation is cancelled, so to change one slot, send everything " +
                "back with that slot changed. Slots are ISO-8601 date-times with an offset, in the " +
                "user's time zone, inside the week. Tasks you aren't shown (hidden from assistants, " +
                "or on a board with connected assistants off) stay as they are. Only the current week or a later one.",
            inputSchema = obj(
                mapOf(
                    "week" to string("'current', 'next', or the week's first day as YYYY-MM-DD."),
                    "tasks" to array(
                        "The whole plan. An empty list clears it.",
                        nested(
                            "A planned task and its time blocks.",
                            mapOf(
                                "taskId" to string("The task's id."),
                                "slots" to array(
                                    "Time blocks, each at most 24 hours.",
                                    nested(
                                        "A time block.",
                                        mapOf(
                                            "start" to string("Start, e.g. 2026-11-24T09:00:00+02:00."),
                                            "end" to string("End, with an offset."),
                                            "label" to string("Optional label for this block.", maxLength = 200),
                                        ),
                                        required = listOf("start", "end"),
                                    ),
                                ),
                                "notes" to string("Optional notes for this task in the plan.", maxLength = 1000),
                            ),
                            required = listOf("taskId", "slots"),
                        ),
                    ),
                    "note" to string(
                        "What the schedule can't show (capacity, why something was deferred), not a recap.",
                        maxLength = 2000,
                    ),
                    "includeHidden" to boolean("Show planned tasks the user hid from assistants in the result."),
                ),
                required = listOf("week", "tasks"),
            ),
            outputSchema = McpOutputSchemas.component("WeekPlan"),
            scope = McpToolScope.PLAN, readOnly = false, destructive = true, idempotent = true, openWorld = true,
        ) { caller, args ->
            plans.submitPlan(
                caller.userId,
                args.requiredString("week"),
                args.boolean("includeHidden") ?: false,
                args.bind(ExternalSubmitPlanRequest::class.java, "week", "includeHidden"),
                caller.readable,
            ).week
        },

        McpTool(
            name = "cancel_event", title = "Cancel event",
            description = "Cancel a one-off event before it starts; the user's calendar gets a cancellation. " +
                "Cancelling an already-cancelled event succeeds.",
            inputSchema = obj(mapOf("eventId" to string("The event's id, from get_week_plan.")), required = listOf("eventId")),
            outputSchema = obj(mapOf("cancelled" to string("The cancelled event's id.")), required = listOf("cancelled")),
            scope = McpToolScope.PLAN, readOnly = false, destructive = true, idempotent = true, openWorld = true,
        ) { caller, args ->
            val eventId = args.uuid("eventId")
            plans.cancelEvent(caller.userId, eventId)
            mapOf("cancelled" to eventId.toString())
        },
    )

    private fun read(
        name: String,
        title: String,
        description: String,
        inputSchema: Map<String, Any>,
        outputSchema: Map<String, Any>,
        handler: (McpCaller, McpArguments) -> Any,
    ) = McpTool(name, title, description, inputSchema, outputSchema, McpToolScope.READ, readOnly = true, destructive = false, idempotent = true, openWorld = false, handler)

    private companion object {
        val PRIORITIES = listOf("low", "medium", "high")

        /** Fields create_task and update_task share. */
        val TASK_FIELDS: Map<String, Map<String, Any>> = mapOf(
            "title" to string("Short title.", maxLength = 500),
            "description" to string("Details, Markdown. Checklists as '- [ ] item'.", maxLength = 5000),
            "url" to string("A link, http:// or https://.", maxLength = 2000),
            "priority" to string("Priority.", enum = PRIORITIES),
            "deadline" to string("Due date, YYYY-MM-DD. Not for a repeating task: use recurrence.dueWithinDays."),
            "estimatedMinutes" to integer("Estimated effort in whole minutes.", minimum = 1),
            "categoryId" to string("Category id on the task's board."),
            "tags" to array("Tag labels. Existing tags match case-insensitively; new ones are created.", string("A tag label.")),
            "relevantFrom" to string("Hide the task from the todo list until this date, YYYY-MM-DD."),
            "hiddenFromAssistant" to boolean("Hide the task from assistants, including you."),
            "recurrence" to nested(
                "Repeat rule. Shapes: {kind: EVERY_N_DAYS or EVERY_N_MONTHS, every}, {kind: WEEKLY, day: 1-7}, " +
                    "{kind: MONTHLY, day: 1-31}, {kind: YEARLY, month, day}; optional dueWithinDays 0-365. " +
                    "The deadline of a repeating task always comes from dueWithinDays (none without it), replacing any it had; " +
                    "relevantFrom is the next occurrence.",
                mapOf(
                    "kind" to string("Rule kind.", enum = RecurrenceKind.allowedValues),
                    "every" to integer("Interval for EVERY_N_DAYS / EVERY_N_MONTHS.", minimum = 1),
                    "day" to integer("Day of week (1 = Monday) or of month.", 1, 31),
                    "month" to integer("Month for YEARLY.", 1, 12),
                    "dueWithinDays" to integer("Days after each occurrence it's due. Omit for no deadline.", 0, 365),
                ),
                required = listOf("kind"),
            ),
        )
    }
}
