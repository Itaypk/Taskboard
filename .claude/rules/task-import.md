---
paths:
  - "src/main/kotlin/dev/itayp/tasker/taskimport/**"
  - "src/main/kotlin/dev/itayp/tasker/taskexport/**"
  - "src/test/kotlin/dev/itayp/tasker/taskimport/**"
  - "src/test/kotlin/dev/itayp/tasker/taskexport/**"
  - "docs/TASK-IMPORT.md"
  - "docs/TASK-EXPORT.md"
---

## Task import from other apps

Uploading another app's export file (#404; `dev.itayp.tasker.taskimport`, `docs/TASK-IMPORT.md`).
A format is a `TaskImportParser` bean that produces the common `PortableProject`; only
`TaskImportWriter` writes, and the summary (`confirm=false`) and the import run the same `plan`.
Not the account restore (`AccountImportService`), which stays separate. The uploaded file is never
stored or logged, and the writer records no per-task change events (they'd flood the planner prompt).
The reverse, a board exported for another app (#432, `dev.itayp.tasker.taskexport`,
`docs/TASK-EXPORT.md`), reads the board into the same `PortableProject` and hands it to a
`TaskExportWriter` per format, which names what its format loses as warnings.
