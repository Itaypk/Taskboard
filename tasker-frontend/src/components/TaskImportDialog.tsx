import { useEffect, useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { fetchBoards, importTasks, type Board, type TaskImportFormat, type TaskImportReport } from '../api';
import { categorizeTaskImportError, type TaskImportErrorCategory } from './importResult';
import { Toggle } from './Toggle';
import { ModalBackdrop } from './ModalBackdrop';
import styles from './TaskImportDialog.module.css';

/** Matches `BoardService.MAX_BOARD_NAME_LENGTH`. */
const MAX_BOARD_NAME = 60;
const NEW_BOARD = '';

interface TaskImportDialogProps {
  file: File;
  format: TaskImportFormat;
  /** The import went through. */
  onImported: (report: TaskImportReport) => void;
  /** The file can't be imported at all (the first summary failed); the result dialog takes over. */
  onFailed: (error: { category: TaskImportErrorCategory; detail?: string }) => void;
  onClose: () => void;
}

/**
 * The summary step of an import from another app: shows what the file holds, lets the user pick
 * the board it goes to, and imports on confirm. The backend is stateless, so every summary and
 * the import itself upload the same file again.
 */
export function TaskImportDialog({ file, format, onImported, onFailed, onClose }: TaskImportDialogProps) {
  const { t } = useTranslation();
  const [summary, setSummary] = useState<TaskImportReport | null>(null);
  const [boards, setBoards] = useState<Board[]>([]);
  const [target, setTarget] = useState(NEW_BOARD);
  const [boardName, setBoardName] = useState('');
  const [includeDuplicates, setIncludeDuplicates] = useState(false);
  const [loading, setLoading] = useState(true);
  const [importing, setImporting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const requestSeq = useRef(0);
  const hasSummary = useRef(false);
  const confirmRef = useRef<HTMLButtonElement>(null);

  // Settings listens for Escape on window too; catch it first so only this dialog closes.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return;
      e.stopPropagation();
      if (!importing) onClose();
    };
    window.addEventListener('keydown', onKey, true);
    return () => window.removeEventListener('keydown', onKey, true);
  }, [importing, onClose]);

  useEffect(() => {
    fetchBoards().then(setBoards).catch(e => console.error('Failed to load boards', e));
  }, []);

  // A summary for the chosen target. Duplicates are always left out here: the toggle only changes
  // which of them get imported, and the counts below account for it.
  useEffect(() => {
    const seq = ++requestSeq.current;
    const first = !hasSummary.current;
    importTasks(file, { format, boardId: target || undefined, confirm: false })
      .then(report => {
        if (seq !== requestSeq.current) return;
        hasSummary.current = true;
        setSummary(report);
        if (first) setBoardName(report.boardName);
        setError(null);
        setLoading(false);
      })
      .catch(err => {
        if (seq !== requestSeq.current) return;
        const failure = categorizeTaskImportError(err);
        if (first) {
          onFailed(failure);
          return;
        }
        setError(failure.detail ?? t('taskImportDialog.summaryFailed'));
        setLoading(false);
      });
    // Re-runs only when the target changes: a new `onFailed`/`t` identity is no reason to upload again.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [file, format, target]);

  useEffect(() => {
    if (!loading) confirmRef.current?.focus();
  }, [loading]);

  const chooseTarget = (value: string) => {
    setLoading(true);
    setError(null);
    setIncludeDuplicates(false);
    setTarget(value);
  };

  const existing = target !== NEW_BOARD;
  const trimmedName = boardName.trim();
  const toImport = summary ? summary.tasks + (includeDuplicates ? summary.duplicates : 0) : 0;
  const canImport = !loading && !importing && summary !== null && toImport > 0
    && (existing || (trimmedName.length > 0 && trimmedName.length <= MAX_BOARD_NAME));

  const submit = async () => {
    if (!canImport) return;
    setImporting(true);
    setError(null);
    try {
      const report = await importTasks(file, {
        format,
        boardId: existing ? target : undefined,
        boardName: existing ? undefined : trimmedName,
        includeDuplicates,
        confirm: true,
      });
      onImported(report);
    } catch (err) {
      const failure = categorizeTaskImportError(err);
      setError(failure.detail ?? t('taskImportDialog.importFailed'));
      setImporting(false);
    }
  };

  return (
    <ModalBackdrop className="modal-overlay modal-overlay--open" onDismiss={() => { if (!importing) onClose(); }}>
      <div className={`modal ${styles.dialog}`} role="dialog" aria-modal="true" aria-labelledby="task-import-title">
        <div className="modal__header">
          <span className="modal__title" id="task-import-title">{t('taskImportDialog.title')}</span>
        </div>
        <div className={`modal__body ${styles.body}`}>
          {summary === null ? (
            <p className={styles.text} role="status">{t('taskImportDialog.reading', { file: file.name })}</p>
          ) : (
            <>
              <div className="field">
                <label className="field__label" htmlFor="task-import-target">{t('taskImportDialog.target')}</label>
                <select
                  id="task-import-target"
                  className="field__select"
                  value={target}
                  disabled={importing}
                  onChange={e => chooseTarget(e.target.value)}
                >
                  <option value={NEW_BOARD}>{t('taskImportDialog.newBoard')}</option>
                  {boards.map(b => <option key={b.id} value={b.id}>{b.name}</option>)}
                </select>
              </div>
              {!existing && (
                <div className="field">
                  <label className="field__label" htmlFor="task-import-name">{t('taskImportDialog.boardName')}</label>
                  <input
                    id="task-import-name"
                    type="text"
                    className="field__input"
                    value={boardName}
                    maxLength={MAX_BOARD_NAME}
                    disabled={importing}
                    onChange={e => setBoardName(e.target.value)}
                  />
                </div>
              )}

              <div className={styles.facts} aria-live="polite" aria-busy={loading}>
                <p className={styles.text}>
                  {t('taskImportDialog.found', { count: summary.tasks + summary.duplicates, file: file.name })}
                </p>
                {summary.duplicates > 0 && (
                  <>
                    <Fact titles={summary.duplicateTitles} total={summary.duplicates}>
                      {t('taskImportDialog.duplicates', { count: summary.duplicates })}
                    </Fact>
                    <Toggle
                      checked={includeDuplicates}
                      onChange={setIncludeDuplicates}
                      disabled={importing}
                      label={t('taskImportDialog.includeDuplicates')}
                    />
                  </>
                )}
                {summary.newCategories.length > 0 && (
                  <p className={styles.note}>
                    {t('taskImportDialog.newCategories', { names: summary.newCategories.join(', ') })}
                  </p>
                )}
                {summary.newTags.length > 0 && (
                  <p className={styles.note}>
                    {t('taskImportDialog.newTags', { names: summary.newTags.join(', ') })}
                  </p>
                )}
                {summary.tasksWithLeftovers > 0 && (
                  <Fact titles={summary.leftoverTitles} total={summary.tasksWithLeftovers}>
                    {t('taskImportDialog.leftovers', { count: summary.tasksWithLeftovers })}
                  </Fact>
                )}
                {summary.truncatedTasks > 0 && (
                  <Fact titles={summary.truncatedTitles} total={summary.truncatedTasks}>
                    {t('taskImportDialog.truncated', { count: summary.truncatedTasks })}
                  </Fact>
                )}
              </div>
            </>
          )}
          {error && <p className="settings-error" role="alert">{error}</p>}
        </div>
        <div className="modal__footer">
          <button type="button" className="btn btn--ghost" onClick={onClose} disabled={importing}>
            {t('taskImportDialog.cancel')}
          </button>
          <button
            ref={confirmRef}
            type="button"
            className="btn btn--primary"
            disabled={!canImport}
            onClick={() => void submit()}
          >
            {importing ? t('taskImportDialog.importing') : t('taskImportDialog.confirm', { count: toImport })}
          </button>
        </div>
      </div>
    </ModalBackdrop>
  );
}

/** One line of the summary, with the affected titles behind a disclosure. */
function Fact({ titles, total, children }: { titles: string[]; total: number; children: ReactNode }) {
  const { t } = useTranslation();
  if (titles.length === 0) return <p className={styles.note}>{children}</p>;
  return (
    <details className={styles.fact}>
      <summary className={styles.note}>{children}</summary>
      <ul className={styles.titles}>
        {titles.map((title, i) => <li key={i}>{title}</li>)}
        {total > titles.length && <li className={styles.more}>{t('taskImportDialog.more', { count: total - titles.length })}</li>}
      </ul>
    </details>
  );
}
