import { useEffect, useId, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  exportAccount, fetchBoards, fetchTaskExportSummary, taskExportUrl,
  type Board, type TaskExportFormat, type TaskExportSummary, type TaskExportWarning,
} from '../api';
import { useBranding } from '../publicConfig';
import { ModalBackdrop } from './ModalBackdrop';
import styles from './ExportDialog.module.css';

/** Per format: the app's name, and its own help page on importing the file (linked, not described). */
const EXPORT_TARGETS: Record<TaskExportFormat, { appName: string; importHelpUrl: string }> = {
  'todoist-csv': {
    appName: 'Todoist',
    importHelpUrl: 'https://www.todoist.com/help/articles/import-or-export-a-project-as-a-csv-file-in-todoist-YC8YvN',
  },
};

/** What the dialog exports: the whole account as our own backup, or one board for another app. */
export type ExportChoice = 'backup' | TaskExportFormat;

/** The choices in display order. */
const CHOICES: ExportChoice[] = ['backup', 'todoist-csv'];

interface ExportDialogProps {
  /** Preselected choice: the board menu opens on a board export, Settings on the backup. */
  initialChoice: ExportChoice;
  /** The board to preselect for a board export; the default board when absent. */
  boardId?: string | null;
  onClose: () => void;
}

/**
 * The one export dialog, opened from the board menu and from Settings → Your data. The backup is
 * always the whole account (its import only fills an empty account, and it carries settings), so
 * only the board exports for other apps pick a board.
 */
export function ExportDialog({ initialChoice, boardId: initialBoardId, onClose }: ExportDialogProps) {
  const { t } = useTranslation();
  const { name: appName } = useBranding();
  const [choice, setChoice] = useState<ExportChoice>(initialChoice);
  const [boards, setBoards] = useState<Board[] | null>(null);
  const [boardId, setBoardId] = useState<string | null>(initialBoardId ?? null);
  const [boardsFailed, setBoardsFailed] = useState(false);
  const titleId = useId();

  // Settings listens for Escape on window too; catch it first so only this dialog closes.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return;
      e.stopPropagation();
      onClose();
    };
    window.addEventListener('keydown', onKey, true);
    return () => window.removeEventListener('keydown', onKey, true);
  }, [onClose]);

  useEffect(() => {
    let cancelled = false;
    fetchBoards()
      .then(list => {
        if (cancelled) return;
        setBoards(list);
        setBoardId(current => (current && list.some(b => b.id === current) ? current : list[0]?.id ?? null));
      })
      .catch(err => {
        console.error('Failed to load boards for export', err);
        if (!cancelled) setBoardsFailed(true);
      });
    return () => { cancelled = true; };
  }, []);

  const choiceName = (c: ExportChoice) => (c === 'backup' ? appName : EXPORT_TARGETS[c].appName);
  const choiceDescription = (c: ExportChoice) =>
    c === 'backup'
      ? t('exportDialog.backup.description', { appName })
      : t('exportDialog.todoist.description', { app: EXPORT_TARGETS[c].appName });

  const choices = (
    <div className={styles.choices} role="radiogroup" aria-label={t('exportDialog.format')}>
      {CHOICES.map(c => (
        <label key={c} className={`${styles.choice} ${choice === c ? styles.choiceOn : ''}`}>
          <input type="radio" name="export-choice" value={c} checked={choice === c} onChange={() => setChoice(c)} />
          <span className={styles.choiceText}>
            <span className={styles.choiceName}>{choiceName(c)}</span>
            <span className={styles.choiceDescription}>{choiceDescription(c)}</span>
          </span>
        </label>
      ))}
    </div>
  );

  return (
    <ModalBackdrop className="modal-overlay modal-overlay--open" onDismiss={onClose}>
      <div className={`modal ${styles.dialog}`} role="dialog" aria-modal="true" aria-labelledby={titleId}>
        <div className="modal__header">
          <span className="modal__title" id={titleId}>{t('exportDialog.title')}</span>
        </div>
        {/* Each choice renders its own body and footer, so the download button always matches it. */}
        {choice === 'backup' ? (
          <BackupExport onClose={onClose} choices={choices} />
        ) : (
          <BoardExport
            format={choice}
            boards={boards}
            boardsFailed={boardsFailed}
            boardId={boardId}
            onBoardChange={setBoardId}
            onClose={onClose}
            choices={choices}
          />
        )}
      </div>
    </ModalBackdrop>
  );
}

/** The whole account as our own file: downloaded through `exportAccount`, which names it. */
function BackupExport({ choices, onClose }: { choices: React.ReactNode; onClose: () => void }) {
  const { t } = useTranslation();
  const [exporting, setExporting] = useState(false);
  const [failed, setFailed] = useState(false);

  const handleDownload = async () => {
    setExporting(true);
    setFailed(false);
    try {
      await exportAccount();
      onClose();
    } catch (e) {
      console.error('Export failed', e);
      setFailed(true);
      setExporting(false);
    }
  };

  return (
    <>
      <div className={`modal__body ${styles.body}`}>
        {choices}
        <div className={styles.details}>
          <p className={styles.note}>{t('exportDialog.backup.restoreHint')}</p>
          {failed && <p className="settings-error" role="alert">{t('exportDialog.backup.failed')}</p>}
        </div>
      </div>
      <div className="modal__footer">
        <button type="button" className="btn btn--ghost" onClick={onClose}>{t('exportDialog.cancel')}</button>
        <button type="button" className="btn btn--primary" onClick={handleDownload} disabled={exporting}>
          {exporting ? t('exportDialog.backup.exporting') : t('exportDialog.download')}
        </button>
      </div>
    </>
  );
}

interface BoardExportProps {
  format: TaskExportFormat;
  boards: Board[] | null;
  boardsFailed: boolean;
  boardId: string | null;
  onBoardChange: (boardId: string) => void;
  choices: React.ReactNode;
  onClose: () => void;
}

/**
 * One board for another app: says how many tasks the file holds and what the format can't carry
 * over as it is, then downloads the file from a plain link.
 */
function BoardExport({ format, boards, boardsFailed, boardId, onBoardChange, choices, onClose }: BoardExportProps) {
  const { t } = useTranslation();
  const [summary, setSummary] = useState<{ boardId: string; value: TaskExportSummary } | null>(null);
  const [failedFor, setFailedFor] = useState<string | null>(null);
  const downloadRef = useRef<HTMLAnchorElement>(null);
  const target = EXPORT_TARGETS[format];
  const selectId = useId();

  useEffect(() => {
    if (!boardId) return;
    let cancelled = false;
    fetchTaskExportSummary(boardId, format)
      .then(result => { if (!cancelled) setSummary({ boardId, value: result }); })
      .catch(err => {
        console.error('Failed to prepare the export', err);
        if (!cancelled) setFailedFor(boardId);
      });
    return () => { cancelled = true; };
  }, [boardId, format]);

  // A summary or failure for another board is stale once the board changes.
  const current = summary?.boardId === boardId ? summary.value : null;
  const failed = boardsFailed || (boardId !== null && failedFor === boardId);
  const canDownload = boardId !== null && current !== null && current.tasks > 0;

  useEffect(() => {
    if (current) downloadRef.current?.focus();
  }, [current]);

  return (
    <>
      <div className={`modal__body ${styles.body}`}>
        {choices}
        {boards && boards.length > 1 && boardId && (
          <div className="field">
            <label className="field__label" htmlFor={selectId}>{t('exportDialog.board')}</label>
            <select
              id={selectId}
              className="field__select"
              value={boardId}
              onChange={e => onBoardChange(e.target.value)}
            >
              {boards.map(b => <option key={b.id} value={b.id}>{b.name}</option>)}
            </select>
          </div>
        )}
        <div className={styles.details}>
          {failed ? (
            <p className="settings-error" role="alert">{t('exportDialog.failed')}</p>
          ) : current === null ? (
            <p className={styles.text} role="status">{t('exportDialog.preparing')}</p>
          ) : (
            <>
              <p className={styles.text}>
                {current.tasks > 0
                  ? t('exportDialog.tasks', { count: current.tasks, file: current.fileName, app: target.appName })
                  : t('exportDialog.empty')}
              </p>
              {current.warnings.length > 0 && (
                <div className={styles.warnings}>
                  {current.warnings.map(w => <Warning key={w.code} warning={w} app={target.appName} />)}
                </div>
              )}
              <p className={styles.note}>{t('exportDialog.notExported')}</p>
              <p className={styles.note}>
                <a className="link-btn" href={target.importHelpUrl} target="_blank" rel="noopener noreferrer">
                  {t('exportDialog.importHelp', { app: target.appName })}
                </a>
              </p>
            </>
          )}
        </div>
      </div>
      <div className="modal__footer">
        <button type="button" className="btn btn--ghost" onClick={onClose}>{t('exportDialog.cancel')}</button>
        {canDownload && (
          <a
            ref={downloadRef}
            className="btn btn--primary"
            href={taskExportUrl(boardId, format)}
            download={current.fileName}
            onClick={onClose}
          >
            {t('exportDialog.download')}
          </a>
        )}
      </div>
    </>
  );
}

/** One thing the format changes, with the tasks or tags concerned behind a disclosure. */
function Warning({ warning, app }: { warning: TaskExportWarning; app: string }) {
  const { t } = useTranslation();
  const text = t(`exportDialog.warning.${warning.code}`, { count: warning.count, app });
  if (warning.examples.length === 0) return <p className={styles.note}>{text}</p>;
  return (
    <details className={styles.warning}>
      <summary className={styles.note}>{text}</summary>
      <ul className={styles.examples}>
        {warning.examples.map((example, i) => <li key={i}>{example}</li>)}
        {warning.count > warning.examples.length && (
          <li className={styles.more}>{t('exportDialog.more', { count: warning.count - warning.examples.length })}</li>
        )}
      </ul>
    </details>
  );
}
