# Proactive Task Helper — design

Status: **in progress** (GitHub issue #232). Steps 1 and 2 below are built; "too big" and "dreading"
go to the planner with canned guidance rather than a dedicated conversation for now.

Some tasks never get done: they're planned and slip week after week, or the planner keeps proposing
them and the user keeps passing. Raising their urgency doesn't help, since the problem is rarely
that the user forgot. The helper notices one such task, asks what's in the way, and turns the answer
into something the plan can use: a smaller first step, a later start date, a reason to do it, or
permission to drop it.

## Principles

- **Rare.** At most one task per planning session, at most once a month per user, and never the same
  task twice in a row. A toggle in Settings → Planning turns it off (on by default).
- **At the start of planning, not the end.** The helper runs between capacity and the planning
  conversation, next to the reconcile step. Whatever it decides (a first step, a new date, an
  archive) is input to the plan that is about to be made. At the end, the plan is already agreed,
  so a breakdown would mean handing back to the planner or revising the plan, and the user is
  ready to leave.
- **Diagnose first.** One deterministic question ("what's in the way?") picks the strategy. The model
  is only needed where it adds something: drafting a breakdown, finding the user's reason to start.
- **Every outcome is optional and reversible.** "Not now" is always an answer, and it ends the helper
  for that task for a while.

## Signals: which tasks are stuck

| Signal | Meaning | Where it comes from |
|---|---|---|
| `reschedule_count` | Planned, then slipped N weeks running | Bumped at finalization for unfinished tasks of last week's plan (`PlanningSessionService.bumpRescheduleCountsForCarriedOverTasks`) |
| `decline_count` | The planner proposed it N times and the user passed | `submit_plan`'s `declined_task_ids`, first finalization only; reset to 0 when the task is planned (`BacklogTaskService.stampPlanningSession`) |

`decline_count` is self-reported by the model (it names the tasks it proposed and the user turned
down), so it's approximate. That's acceptable: a miscount by one shifts when the helper shows up, it
doesn't trigger anything on its own. The alternatives were worse: counting "in the candidate list
but not planned" counts the *model* ignoring a task, and a structured proposal step would change the
planning UX just to get a counter.

### Picking the task

Eligible: open, not hidden from the assistant, on an AI-allowed board (the breakdown branch reads the
content; it's simpler to leave restricted boards out entirely than to offer half the strategies),
relevant now (`relevant_from` empty or past), and `reschedule_count ≥ 3` or `decline_count ≥ 3`
(threshold to tune). Not offered when the capacity answer was "skip" or "heavy".

Among eligible tasks: the highest of the two counts, then the oldest. A task the helper handled
(whatever the outcome, including "not now") gets a cooldown (say 8 weeks), stored on the task as
`helper_offered_at`. The monthly cap is `user_settings.task_helper_last_offered_at`.

## Flow

```
AWAITING_CAPACITY
  └─► (capacity not skip/heavy, toggle on, cap allows, eligible task exists)
AWAITING_HELPER_OFFER                     ← deterministic, no LLM
  "‹Task› has slipped 3 weeks running. Want to figure out what's in the way?"
  (decline-driven: "I've suggested ‹Task› 3 times and you passed. Still something you want?")
  [Let's look at it] [Keep it as is] [Archive it]
  └─► "Let's look at it"
AWAITING_HELPER_DIAGNOSIS                 ← deterministic, no LLM
  "What's in the way?"
  [Too big or unclear] [Can't do it yet] [I keep dreading it]
  [Not important anymore] [Just been busy]
  └─► strategy (below), which may run a short AI exchange
RECONCILE (as today, minus the helper's task) → ASSEMBLE_PROMPT
  └─► "too big", "dreading", or words the user typed instead of a button: the planner opens
      with the task (a "help getting unstuck" section, only in that session's prompt)
  └─► "just busy": a plain carry-over
```

Built in `StuckTaskHelper` (the questions and the no-AI branches) and `WeeklyPlanningOrchestrator`
(`AWAITING_HELPER_REPLY`). If the stuck task is also in the reconcile queue, the helper replaces its
reconcile question, so the user isn't asked about the same task twice; its offer then also has
"It's done already", and "Keep it as is" carries it over like reconcile's "carry" would.

### Who runs the AI branches

The design called for the helper to be its own small conversation (own prompt and tools), with the
planner only seeing the outcome. v1 hands "too big" and "dreading" to the planner instead: it already
has `create_task` and `update_task`, and with essentially one planning user there's too little
feedback to justify a second conversation before we've seen the planner do it. What makes this work
is the guidance, which is a template of its own (`prompts/weekly-planning/task-helper-guidance.md`:
the strategies below, examples, and "use what you know about the user"). It's added to the prompt
only in a session where the helper handed a task over, and a dedicated conversation can load the same
file if the planner turns out to do this badly. `update_task` has a `description_append` argument so
a checklist or a reward line doesn't mean resending (and risking) the rest of the notes.

## Strategies

| Diagnosis | Strategy | Result |
|---|---|---|
| Too big or unclear | **Break down.** The model drafts the parts and proposes one of two shapes, which the user can switch | *Checklist* when the parts are small, sequential steps of one job: appended to the description (shows as sub-task progress on the card). *Separate tasks* when the parts are large or each has value on its own: new tasks in the same category, and the original is archived (or kept, renamed, as the first part) so no umbrella task is left to get stuck. Either way, one concrete first step goes into this week's plan |
| Can't do it yet | **Start later.** In a week, two weeks, or a month | `relevant_from` set; the task leaves the planner until then. A specific date, or blocked on a person: the user types it, and the planner takes it from there (`relevant_from`, or a "follow up with X" task) |
| I keep dreading it | **Motivation**, picked per task by the model: | |
| | *With someone*: do it with another person (exercise is the classic) | A new small task, "Set up time with Dana to exercise", planned early this week; the original stays |
| | *Temptation bundling*: only do something you enjoy while doing it ("listen to that podcast") | One line in the description |
| | *Reward*: decide on a treat for after | One line in the description |
| | *Tiny timebox*: "15 minutes, just open it" | A short slot this week |
| Not important anymore | **Let go** | Archive, or keep it but stop suggesting it (lower priority / hide from assistant) |
| Just been busy | **Nothing** | Plain carry-over; the cooldown keeps the helper away from this task |

Bundling fits exercise, not "call the contractor"; the model only offers the motivation options that
make sense for the task. A line written into the description reaches the user when it matters:
AI-written slot reminders already read the description (`ReminderMessageAgent`), and their prompt
has one line asking them to mention a reward or bundle when there is one. Long notes are clipped to
their start and their end, so a line appended last still reaches the reminder. Nothing is enforced, and
nothing can be. The point is to help the user find their own reason at the moment they start.

Strategies deliberately left out: emailing a third party for "with someone" (outbound mail to people
who aren't users), and putting the reward on the calendar (effort out of proportion to the value).
Splitting into separate tasks goes through the usage limits (`UsageLimitService.requireRoomFor…`) as
one batch, so a split near a cap fails as a whole and the helper falls back to a checklist.

## Channels

Everything above is `ChannelMessage.Choice` + text, so it renders on web and Telegram like the
capacity and reconcile questions. Nothing new is needed in the channel layer.

## Measuring whether it helps

- `tasker.planning.task_helper{outcome}`: `offered`, then one of `kept`, `done`, `archived`,
  `start_later`, `stop_suggesting`, `busy`, `too_big`, `dreading`, `own_words`.
- Per task, whether it was completed (or archived on purpose) within 3 weeks of the helper. If most
  answers are "just been busy" or nothing moves afterwards, the feature isn't earning its prompt and
  should go.

## Plan

1. **Decline signal** (built): `decline_count` column, `declined_task_ids` on `submit_plan`, `declined=N`
   and `rescheduled=N` annotations in the planner prompt. Lets the counts build up before anything reads them.
2. **Helper v1** (built): settings toggle, eligibility + cooldown columns (changeset 029), the
   deterministic steps and no-AI branches, the planner hand-off with the guidance template,
   `description_append`, the reminder prompt line, and the outcome counter.
3. **Dedicated helper conversation**, only if the planner hand-off doesn't do well: its own prompt
   (reusing the guidance template) and tools, the planner seeing only the outcome.
4. **Done-within-3-weeks measurement**, then tune thresholds and cooldown.

## Trying it locally

`dev-planning.html` (dev profile) has a "Stuck-task helper" panel on its preferences step, backed by
`DevTaskHelperController`. It lists the open tasks with their slip and pass counts, says which task
the helper would pick (or why a task isn't eligible), sets a task's count to the threshold, and
clears the monthly cap and per-task cooldowns. It seeds real counts rather than forcing the helper
on, so a session started there runs the real selection and the real hand-off to the planner.
Answering "Heavy week" at the capacity question keeps the helper quiet, as in production.

## Known gap

The stale slate (`PlannerTaskSelector`, oldest untouched tasks) doesn't rotate: a task the user
keeps passing on isn't edited, so it stays the oldest and comes back every week. The `declined=N`
annotation tells the planner not to keep pushing it; demoting declined tasks in the stale ordering
is a possible follow-up if that isn't enough.
