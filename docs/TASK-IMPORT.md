# Importing tasks from other apps

People can bring their tasks over by uploading the file another task app exports (epic #404, design
#405). This is separate from the account restore (`POST /api/v1/account/import`,
`AccountImportService`), which only takes our own export into a fresh account.

Code: `dev.itayp.tasker.taskimport`. The reverse direction is `docs/TASK-EXPORT.md`.

## Pipeline

```
upload ─► TaskImportParser (one per format) ─► PortableProject ─► TaskImportWriter.plan ─► report
                                                                          │ confirm=true
                                                                          └─► TaskImportWriter.write
```

- **Parsers** turn a file into the common model (`PortableModel.kt`) and nothing else: no database,
  no limits. Adding a format means adding a `TaskImportParser` bean and an `ImportFormat` value.
- **The writer** is the only code that writes. `plan` fits the model to our limits and the target
  board, and `write` stores the plan. The summary step and the real import run the same `plan`, so
  their counts agree.
- **Recurrence text** ("every friday") goes through `RecurrenceTextParser`. Today that's
  `SimpleEnglishRecurrenceParser`, a small English-only set. A fuller parser can replace the bean
  without touching the format parsers.

## Behavior

- **Two uploads, no server state.** `POST /api/v1/imports` (multipart: `file`, `format`, optional
  `boardId`, `boardName`, `includeDuplicates`, `confirm`) returns a `TaskImportReport`. With
  `confirm=false` it writes nothing. The client sends the same file again with `confirm=true`.
- **Target.** By default a new board with only the categories the import needs (no seeded
  defaults), named after the file, or "Imported from <app>". With `boardId` it's an existing board
  the user is a member of. Groups match categories by label (case-insensitive) and are created when
  missing. Tasks without a group go to a localized "Imported" category.
- **Fields we can't represent** are appended to the description under a localized "From <app>, not
  imported as fields:" heading, and the report counts and lists those tasks. Sub-tasks become a
  markdown checklist, and comments go under "Comments:".
- **Duplicates** on an existing board (normalized title + deadline, or + "recurring") are skipped
  unless `includeDuplicates`. This is best effort by design.
- **Limits.** 2 MB per file, 2,000 tasks per import, the task API's field limits, and the usage limits (#431, `UsageLimitService`: tasks, boards, categories and tags). `plan` checks the usage limits for everything the import would create, so the summary already answers 409 with the limit's code and nothing is half-written. Over-long
  values are cut, never rejected, and reported. The hosted Nginx allows 4 MB bodies on this vhost
  (itayp-dev `max_body_size`), above Spring's 3 MB multipart limit, so the app answers an oversized
  file itself.
- **No change events.** The writer doesn't record a CREATED event per task: those brief the next
  planning session verbatim, and a big import would flood that prompt. Watermarks are still bumped.
- **Privacy.** The file is never stored. Logs carry counts and ids, never content. Error `detail`s
  name columns and counts, not values.

## Web UI

Settings → Your data → "Import from another app" has one button per format
(`TASK_IMPORT_SOURCES` in `DataSection.tsx`). Picking a file opens `TaskImportDialog`, which runs
the summary against a new board named after the file, and again whenever the user picks another
target. Duplicates are always left out of the summary request: the "Import them anyway" toggle only
changes the count shown and the `includeDuplicates` sent on confirm. A file that can't be imported
at all, and a finished import, go to the shared `ImportResultDialog`. "Open the board" reloads the
app onto the board the tasks went to. Usage-limit refusals stay inline in the summary dialog, so the
user can pick another target.

## Formats

### Todoist CSV (`todoist-csv`, #429)

One project per file ([format reference](https://www.todoist.com/help/articles/import-or-export-a-project-as-a-csv-file-in-todoist-YC8YvN)).
Columns are read by header name, and only `TYPE` and `CONTENT` are required.

| Todoist | Here |
|---|---|
| `section` row | category for the tasks after it |
| `@label` in `CONTENT` | tag (removed from the title) |
| `PRIORITY` 1 / 2 / 3 / 4 | high / medium / low / none |
| `INDENT` > 1 | checklist line in the top-level task. Its own date, priority, estimate and assignee become a "Sub-task" leftover |
| `note` row | comment on the task above |
| `DEADLINE` | deadline |
| `DATE` | deadline if there's no `DEADLINE` and it's a date (ISO or "Mar 31 2027"). A time of day is kept as text |
| recurring `DATE` | a rule when the recurrence parser maps it, otherwise a "Repeats" leftover |
| `DURATION` (minutes) | estimate |
| `RESPONSIBLE` | "Assigned to" leftover |

Todoist leaves completed tasks out of this export.
