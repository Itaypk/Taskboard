import { ApiError, fetchTask, notifyError, updateTask, type RequestConfig } from './api';
import type { Task } from './types';

/**
 * Saving a task without losing someone else's change (#450).
 *
 * The server refuses a `PUT` built from a stale copy with a 409. What to do next depends on the edit:
 * - `reapply`: a one-field action (done, reopen, "do it now") whose intent doesn't depend on the rest
 *   of the task. It is simply redone on the latest copy.
 * - `ask`: an edit built on what the user saw (the drawer, a checklist tick). It is retried only when
 *   nothing a person edits has changed (the conflict came from a reorder, a plan stamp, an assignment);
 *   otherwise it fails with a {@link TaskEditConflictError} carrying the latest copy, and the user decides.
 */
export type ConflictPolicy = 'reapply' | 'ask';

export type TaskPayload = Omit<Task, 'id' | 'createdAt' | 'sortKey'>;

/** A task as the full-replace `PUT` takes it. */
export const payloadOf = ({ id: _id, createdAt: _ca, sortKey: _sk, ...payload }: Task): TaskPayload => payload;

export class TaskEditConflictError extends Error {
  readonly latest: Task;

  constructor(latest: Task) {
    super(`Task ${latest.id} was changed elsewhere`);
    this.name = 'TaskEditConflictError';
    this.latest = latest;
  }
}

export const isEditConflict = (e: unknown): boolean =>
  e instanceof ApiError && e.status === 409 && e.code === 'TASK_EDIT_CONFLICT';

/**
 * Whether two copies of a task agree on everything the full-replace `PUT` writes. Fields outside it
 * (sort order, assignee, plan stamp) bump the version too, but overwriting them is impossible, so a
 * change there is no reason to stop a save.
 */
export function sameEditableContent(a: Task, b: Task): boolean {
  const editable = (task: Task) => JSON.stringify([
    task.title,
    task.description ?? '',
    task.url ?? '',
    task.priority ?? null,
    task.deadline ?? '',
    task.relevantFrom ?? '',
    task.estimatedMinutes ?? null,
    task.status,
    task.categoryId,
    task.tags.map(tag => `${tag.colorId}:${tag.label}`).sort(),
    task.hiddenFromAssistant ?? false,
    task.recurrence ?? null,
  ]);
  return editable(a) === editable(b);
}

/**
 * `PUT`s `edit(base)` with `base.version`, resolving a 409 by `policy`. `edit` gets the copy to build
 * on: `base` first, the latest copy when a `reapply` is redone.
 *
 * The first attempt never toasts, since a conflict is usually resolved here; any other failure is
 * reported the way `config` asks before it is rethrown.
 */
export async function saveTaskEdit(
  boardId: string,
  base: Task,
  edit: (from: Task) => TaskPayload,
  policy: ConflictPolicy,
  config?: RequestConfig,
): Promise<Task> {
  try {
    return await updateTask(boardId, base.id, { ...edit(base), version: base.version }, { emitErrors: false });
  } catch (e) {
    if (!isEditConflict(e)) {
      if (config?.emitErrors !== false && e instanceof ApiError && e.status !== 401) notifyError(e.userMessage);
      throw e;
    }
  }
  const latest = await fetchTask(boardId, base.id, config);
  if (policy === 'ask' && !sameEditableContent(base, latest)) throw new TaskEditConflictError(latest);
  const from = policy === 'reapply' ? latest : base;
  return updateTask(boardId, base.id, { ...edit(from), version: latest.version }, config);
}
