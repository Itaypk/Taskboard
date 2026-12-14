# Exporting a board for other apps

People can take a board's tasks to another task app as a file that app imports (#432). This is
separate from the account export (`GET /api/v1/account/export`), which stays our own full-fidelity
backup format. Its mirror image is the import from other apps, `docs/TASK-IMPORT.md`.

Code: `dev.itayp.tasker.taskexport`.

## Pipeline

```
board ─► BoardProjectReader ─► PortableProject ─► TaskExportWriter (one per format) ─► file + warnings
```

- **The reader** turns a board into the same common model the import parsers produce
  (`taskimport/PortableModel.kt`): every non-tutorial task in board order, closed ones included,
  and every category, empty ones included (`PortableProject.groups`).
- **Writers** decide what their format can hold and name what it can't as `ExportWarning`s
  (format-independent codes the SPA localizes). Adding a format means adding a `TaskExportWriter`
  bean and an `ExportFormat` value.
- **Recurrence text** goes through `RecurrenceTextWriter`, the reverse of `RecurrenceTextParser`.
  `SimpleEnglishRecurrenceWriter` writes only phrasings `SimpleEnglishRecurrenceParser` reads back
  to the same rule.

## Behavior

- `GET /api/v1/boards/{boardId}/export/summary?format=…` returns the task count, file name and
  warnings; `GET /api/v1/boards/{boardId}/export?format=…` downloads the file. Both are member-only
  and run the same code. The file is named after the board, since Todoist and our own import name
  the project after the file.
- Read-only, so no usage limits apply. Logs carry counts and ids, never content.
- Not exported: assignee, "available from", hidden-from-assistant.

## Web UI

One `ExportDialog` serves both entry points: the board menu's "Export board…" opens it on Todoist
and the active board, and Settings → Your data → "Export…" opens it on the account backup
(`GET /api/v1/account/export`, labeled with the instance's app name). The backup is always the
whole account, since its import only fills an empty account and carries settings, so only board
exports pick a board. For a board export it shows the summary, the warnings (with the tasks or tags
concerned behind a disclosure), a link to the target app's own import help, and a plain download
link.

## Formats

### Todoist CSV (`todoist-csv`)

The format the Todoist import reads (`docs/TASK-IMPORT.md`), so an export imports back into a new
board with the same tasks, fields, categories and per-category order (pinned by
`TaskExportIntegrationTest`), except for the warnings below.

| Here | Todoist CSV |
|---|---|
| Category | `section` row with its tasks under it (empty categories too) |
| Tags | `@label` in `CONTENT`; spaces and `@` become `_` |
| Priority high / medium / low / none | `PRIORITY` 1 / 2 / 3 / 4 |
| Deadline (not recurring) | `DEADLINE`, ISO date |
| Recurrence | `DATE` as English text (`every 3 days`, `every friday`, `every 15th`, `every last day`, `every jan 31`) |
| Estimate | `DURATION`, `DURATION_UNIT=minute` |
| Description, link | `DESCRIPTION`, the link appended after a blank line |

Warnings: done and archived tasks are left out (the format has none); over 300 tasks (Todoist's
per-file limit); tags renamed; titles with an `@word` (Todoist and our import both read it as a
label); recurring tasks whose deadline isn't the occurrence day, or that have none (written as due
on the day). A recurring task's next occurrence isn't carried over either: the app importing it
counts from the day of the import.

Cells aren't escaped against spreadsheet formulas (a leading `=`): a prefix would show up in
Todoist, and the file is meant for an importer, not a spreadsheet.
