import { ApiError, type ImportSummary, type TaskImportReport } from '../api';

/** Mirrors the backend's `ImportErrorCategory` (`service/ImportException.kt`). */
export type ImportErrorCategory =
  | 'CORRUPTED_FILE'
  | 'UNSUPPORTED_VERSION'
  | 'ACCOUNT_NOT_EMPTY'
  | 'INTERNAL_ERROR';

/**
 * Why an import from another app failed: the backend's `TaskImportErrorCode`, a usage limit
 * (`detail` then carries the localized limit line), or anything else.
 */
export type TaskImportErrorCategory =
  | 'FILE_TOO_LARGE'
  | 'UNREADABLE_FILE'
  | 'NO_TASKS'
  | 'TOO_MANY_TASKS'
  | 'LIMIT_REACHED'
  | 'INTERNAL_ERROR';

export type ImportResult =
  | { kind: 'success'; summary: ImportSummary }
  | { kind: 'error'; category: ImportErrorCategory; detail?: string }
  | { kind: 'tasksImported'; report: TaskImportReport }
  | { kind: 'taskImportError'; category: TaskImportErrorCategory; detail?: string };

const KNOWN_CATEGORIES: readonly ImportErrorCategory[] = [
  'CORRUPTED_FILE', 'UNSUPPORTED_VERSION', 'ACCOUNT_NOT_EMPTY', 'INTERNAL_ERROR',
];

/**
 * Maps a thrown import error to a category + a technical detail line. Prefers the backend's stable
 * `code`; falls back to the HTTP status (a 400 means a bad request body → corrupted file) and finally
 * to a generic internal error for network failures and unknowns.
 */
export function categorizeImportError(err: unknown): { category: ImportErrorCategory; detail?: string } {
  if (err instanceof ApiError) {
    if (err.code && (KNOWN_CATEGORIES as string[]).includes(err.code)) {
      return { category: err.code as ImportErrorCategory, detail: err.userMessage };
    }
    if (err.status === 400) return { category: 'CORRUPTED_FILE', detail: err.userMessage };
    return { category: 'INTERNAL_ERROR', detail: err.userMessage };
  }
  return { category: 'INTERNAL_ERROR', detail: err instanceof Error ? err.message : undefined };
}

const TASK_IMPORT_CODES: readonly TaskImportErrorCategory[] = [
  'FILE_TOO_LARGE', 'UNREADABLE_FILE', 'NO_TASKS', 'TOO_MANY_TASKS',
];

/**
 * The task-import counterpart of [categorizeImportError]. A 409 is a usage limit, whose message
 * the api layer has already localized; another 400 means the file couldn't be read.
 */
export function categorizeTaskImportError(err: unknown): { category: TaskImportErrorCategory; detail?: string } {
  if (err instanceof ApiError) {
    if (err.code && (TASK_IMPORT_CODES as string[]).includes(err.code)) {
      return { category: err.code as TaskImportErrorCategory };
    }
    if (err.status === 409) return { category: 'LIMIT_REACHED', detail: err.userMessage };
    if (err.status === 400) return { category: 'UNREADABLE_FILE', detail: err.userMessage };
    return { category: 'INTERNAL_ERROR', detail: err.userMessage };
  }
  return { category: 'INTERNAL_ERROR', detail: err instanceof Error ? err.message : undefined };
}
