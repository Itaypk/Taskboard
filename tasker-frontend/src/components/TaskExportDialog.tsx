import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { fetchTaskExportSummary, taskExportUrl, type TaskExportFormat, type TaskExportSummary, type TaskExportWarning } from '../api';
import styles from './TaskExportDialog.module.css';

/** Per format: the app's name, and its own help page on importing the file (linked, not described). */
const EXPORT_TARGETS: Record<TaskExportFormat, { appName: string; importHelpUrl: string }> = {
  'todoist-csv': {
    appName: 'Todoist',
    importHelpUrl: 'https://www.todoist.com/help/articles/import-or-export-a-project-as-a-csv-file-in-todoist-YC8YvN',
  },
};

interface TaskExportDialogProps {
  boardId: string;
  format: TaskExportFormat;
  onClose: () => void;
}

/**
 * Exports the board for another app: says how many tasks the file holds and what the format can't
 * carry over as it is, then downloads the file from a plain link.
 */
export function TaskExportDialog({ boardId, format, onClose }: TaskExportDialogProps) {
  const { t } = useTranslation();
  const [summary, setSummary] = useState<TaskExportSummary | null>(null);
  const [failed, setFailed] = useState(false);
  const downloadRef = useRef<HTMLAnchorElement>(null);
  const target = EXPORT_TARGETS[format];

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);

  useEffect(() => {
    let cancelled = false;
    fetchTaskExportSummary(boardId, format)
      .then(result => { if (!cancelled) setSummary(result); })
      .catch(err => {
        console.error('Failed to prepare the export', err);
        if (!cancelled) setFailed(true);
      });
    return () => { cancelled = true; };
  }, [boardId, format]);

  useEffect(() => {
    if (summary) downloadRef.current?.focus();
  }, [summary]);

  const canDownload = summary !== null && summary.tasks > 0;

  return (
    <div
      className="modal-overlay modal-overlay--open"
      onClick={e => { if (e.target === e.currentTarget) onClose(); }}
    >
      <div className={`modal ${styles.dialog}`} role="dialog" aria-modal="true" aria-labelledby="task-export-title">
        <div className="modal__header">
          <span className="modal__title" id="task-export-title">
            {t('taskExportDialog.title', { app: target.appName })}
          </span>
        </div>
        <div className={`modal__body ${styles.body}`}>
          {failed ? (
            <p className="settings-error" role="alert">{t('taskExportDialog.failed')}</p>
          ) : summary === null ? (
            <p className={styles.text} role="status">{t('taskExportDialog.preparing')}</p>
          ) : (
            <>
              <p className={styles.text}>
                {summary.tasks > 0
                  ? t('taskExportDialog.tasks', { count: summary.tasks, file: summary.fileName, app: target.appName })
                  : t('taskExportDialog.empty')}
              </p>
              {summary.warnings.length > 0 && (
                <div className={styles.warnings}>
                  {summary.warnings.map(w => <Warning key={w.code} warning={w} app={target.appName} />)}
                </div>
              )}
              <p className={styles.note}>{t('taskExportDialog.notExported')}</p>
              <p className={styles.note}>
                <a className="link-btn" href={target.importHelpUrl} target="_blank" rel="noopener noreferrer">
                  {t('taskExportDialog.importHelp', { app: target.appName })}
                </a>
              </p>
            </>
          )}
        </div>
        <div className="modal__footer">
          <button type="button" className="btn btn--ghost" onClick={onClose}>{t('taskExportDialog.cancel')}</button>
          {canDownload && (
            <a
              ref={downloadRef}
              className="btn btn--primary"
              href={taskExportUrl(boardId, format)}
              download={summary.fileName}
              onClick={onClose}
            >
              {t('taskExportDialog.download')}
            </a>
          )}
        </div>
      </div>
    </div>
  );
}

/** One thing the format changes, with the tasks or tags concerned behind a disclosure. */
function Warning({ warning, app }: { warning: TaskExportWarning; app: string }) {
  const { t } = useTranslation();
  const text = t(`taskExportDialog.warning.${warning.code}`, { count: warning.count, app });
  if (warning.examples.length === 0) return <p className={styles.note}>{text}</p>;
  return (
    <details className={styles.warning}>
      <summary className={styles.note}>{text}</summary>
      <ul className={styles.examples}>
        {warning.examples.map((example, i) => <li key={i}>{example}</li>)}
        {warning.count > warning.examples.length && (
          <li className={styles.more}>{t('taskExportDialog.more', { count: warning.count - warning.examples.length })}</li>
        )}
      </ul>
    </details>
  );
}
