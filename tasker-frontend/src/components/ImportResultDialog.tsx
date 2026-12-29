import { useEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import styles from './ImportResultDialog.module.css';
import { useBranding } from '../publicConfig';
import type { ImportErrorCategory, ImportResult, TaskImportErrorCategory } from './importResult';
import { TASK_IMPORT_MAX_TASKS } from '../api';
import { ModalBackdrop } from './ModalBackdrop';

interface ImportResultDialogProps {
  result: ImportResult | null;
  /** Called when the dialog is dismissed. On a successful import the caller reloads the app (onto the imported board, for tasks). */
  onClose: () => void;
}

const EMAIL_SKIP_MESSAGE_KEYS: Record<string, string> = {
  ACCOUNT_HAS_EMAIL: 'importResultDialog.emailSkip.accountHasEmail',
  TAKEN: 'importResultDialog.emailSkip.taken',
};

/** Translation-key pairs per error category. `support` toggles the "Contact support" mailto link. */
const ERROR_COPY_KEYS: Record<ImportErrorCategory, { title: string; body: string; support: boolean }> = {
  CORRUPTED_FILE: {
    title: 'importResultDialog.errors.corruptedFile.title',
    body: 'importResultDialog.errors.corruptedFile.body',
    support: true,
  },
  UNSUPPORTED_VERSION: {
    title: 'importResultDialog.errors.unsupportedVersion.title',
    body: 'importResultDialog.errors.unsupportedVersion.body',
    support: true,
  },
  ACCOUNT_NOT_EMPTY: {
    title: 'importResultDialog.errors.accountNotEmpty.title',
    body: 'importResultDialog.errors.accountNotEmpty.body',
    support: false,
  },
  INTERNAL_ERROR: {
    title: 'importResultDialog.errors.internalError.title',
    body: 'importResultDialog.errors.internalError.body',
    support: true,
  },
};

/** Task imports from other apps. LIMIT_REACHED has no body key: its localized limit line is the body. */
const TASK_IMPORT_ERROR_COPY_KEYS: Record<TaskImportErrorCategory, { title: string; body?: string; support: boolean }> = {
  FILE_TOO_LARGE: {
    title: 'importResultDialog.taskErrors.fileTooLarge.title',
    body: 'importResultDialog.taskErrors.fileTooLarge.body',
    support: false,
  },
  UNREADABLE_FILE: {
    title: 'importResultDialog.taskErrors.unreadableFile.title',
    body: 'importResultDialog.taskErrors.unreadableFile.body',
    support: true,
  },
  NO_TASKS: {
    title: 'importResultDialog.taskErrors.noTasks.title',
    body: 'importResultDialog.taskErrors.noTasks.body',
    support: false,
  },
  TOO_MANY_TASKS: {
    title: 'importResultDialog.taskErrors.tooManyTasks.title',
    body: 'importResultDialog.taskErrors.tooManyTasks.body',
    support: false,
  },
  LIMIT_REACHED: {
    title: 'importResultDialog.taskErrors.limitReached.title',
    support: false,
  },
  INTERNAL_ERROR: {
    title: 'importResultDialog.errors.internalError.title',
    body: 'importResultDialog.errors.internalError.body',
    support: true,
  },
};

export function ImportResultDialog({ result, onClose }: ImportResultDialogProps) {
  const { t, i18n } = useTranslation();
  const { supportEmail } = useBranding();
  const buttonRef = useRef<HTMLButtonElement>(null);
  const open = result !== null;

  useEffect(() => {
    const handler = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    if (open) {
      window.addEventListener('keydown', handler);
      buttonRef.current?.focus();
    }
    return () => window.removeEventListener('keydown', handler);
  }, [open, onClose]);

  if (!result) return null;

  const success = result.kind === 'success' || result.kind === 'tasksImported';
  const errorCopy = result.kind === 'error'
    ? ERROR_COPY_KEYS[result.category]
    : result.kind === 'taskImportError' ? TASK_IMPORT_ERROR_COPY_KEYS[result.category] : undefined;
  const title = success ? t('importResultDialog.successTitle') : t(errorCopy!.title);
  const emailSkipKey = result.kind === 'success' ? EMAIL_SKIP_MESSAGE_KEYS[result.summary.emailSkipReason ?? ''] : undefined;
  const emailNote = emailSkipKey ? t(emailSkipKey) : undefined;
  const errorBody = errorCopy?.body
    ? t(errorCopy.body, { max: new Intl.NumberFormat(i18n.language).format(TASK_IMPORT_MAX_TASKS) })
    : undefined;
  const closeLabel = result.kind === 'tasksImported'
    ? t('importResultDialog.openBoard')
    : success ? t('importResultDialog.reload') : t('importResultDialog.close');

  return (
    <ModalBackdrop className="modal-overlay modal-overlay--open" onDismiss={onClose}>
      <div
        className={`modal ${styles.dialog}`}
        role="alertdialog"
        aria-modal="true"
        aria-labelledby="import-result-title"
        aria-describedby="import-result-body"
      >
        <div className="modal__header">
          <span className="modal__title" id="import-result-title">{title}</span>
        </div>
        <div className={`modal__body ${styles.body}`} id="import-result-body">
          {result.kind === 'success' && (
            <>
              <p className={styles.text}>
                {t('importResultDialog.imported', {
                  tasks: t('importResultDialog.tasksCount', { count: result.summary.tasks }),
                  tags: t('importResultDialog.tagsCount', { count: result.summary.tags }),
                  categories: t('importResultDialog.categoriesCount', { count: result.summary.categories }),
                })}
              </p>
              {emailNote && (
                <p className={styles.note}>{emailNote}</p>
              )}
            </>
          )}
          {result.kind === 'tasksImported' && (
            <>
              <p className={styles.text}>
                {t('importResultDialog.tasksImported', {
                  tasks: t('importResultDialog.tasksCount', { count: result.report.tasks }),
                  board: result.report.boardName,
                })}
              </p>
              {result.report.tasksWithLeftovers > 0 && (
                <p className={styles.note}>
                  {t('importResultDialog.leftoversNote', { count: result.report.tasksWithLeftovers })}
                </p>
              )}
            </>
          )}
          {errorCopy && (
            <>
              {errorBody && <p className={styles.text}>{errorBody}</p>}
              {'detail' in result && result.detail && <p className={styles.detail}>{result.detail}</p>}
              {errorCopy.support && (
                <p className={styles.note}>
                  {t('importResultDialog.stillStuck')}{' '}
                  {/* Support inbox reads this subject line — kept English per the admin-facing-output convention (docs/I18N.md). */}
                  <a className="link-btn" href={`mailto:${supportEmail}?subject=${encodeURIComponent('Backlog import problem')}`}>
                    {t('importResultDialog.contactSupport')}
                  </a>
                </p>
              )}
            </>
          )}
        </div>
        <div className="modal__footer">
          <button
            ref={buttonRef}
            type="button"
            className="btn btn--primary"
            onClick={onClose}
          >
            {closeLabel}
          </button>
        </div>
      </div>
    </ModalBackdrop>
  );
}
