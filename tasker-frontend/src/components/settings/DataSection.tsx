import { useRef, useState, type ChangeEvent } from 'react';
import { useTranslation } from 'react-i18next';
import {
  deleteAccount, exportAccount, importAccount, TASK_IMPORT_MAX_FILE_BYTES,
  type ImportSummary, type TaskImportFormat, type TaskImportReport,
} from '../../api';
import { ImportResultDialog } from '../ImportResultDialog';
import { categorizeImportError, type ImportResult, type TaskImportErrorCategory } from '../importResult';
import { TaskImportDialog } from '../TaskImportDialog';
import styles from './SettingsSections.module.css';

/** Matches `ACTIVE_BOARD_KEY` in `Board.tsx`: an import opens on the board it went to. */
const ACTIVE_BOARD_KEY = 'backlog.activeBoardId';

/** Apps we import from; the order is the button order. */
interface TaskImportSource {
  format: TaskImportFormat;
  app: string;
  accept: string;
  /** The app's own help page on exporting: their menus change, so we link rather than describe them. */
  exportHelpUrl: string;
}

const TASK_IMPORT_SOURCES: TaskImportSource[] = [
  {
    format: 'todoist-csv',
    app: 'Todoist',
    accept: '.csv,text/csv',
    exportHelpUrl: 'https://www.todoist.com/help/account-and-billing/security/import-or-export-a-project-as-a-csv-file-in-todoist-YC8YvN',
  },
];

interface Props {
  onAccountDeleted: () => void;
  /** Lets the dialog's Escape key cancel a pending delete confirmation instead of closing. */
  onDeleteConfirmChange: (pending: boolean) => void;
  deleteConfirm: boolean;
}

/** Export, import, and deleting the account. */
export function DataSection({ onAccountDeleted, deleteConfirm, onDeleteConfirmChange }: Props) {
  const { t } = useTranslation();
  const [deleting, setDeleting] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [importing, setImporting] = useState(false);
  const [importResult, setImportResult] = useState<ImportResult | null>(null);
  const importInputRef = useRef<HTMLInputElement | null>(null);
  const [taskImport, setTaskImport] = useState<{ file: File; format: TaskImportFormat } | null>(null);
  const taskImportInputRef = useRef<HTMLInputElement | null>(null);
  const [taskImportFormat, setTaskImportFormat] = useState<TaskImportFormat>(TASK_IMPORT_SOURCES[0].format);
  const busy = exporting || deleting || importing || taskImport !== null;

  const handleExport = async () => {
    setExporting(true);
    try {
      await exportAccount();
    } catch (e) {
      console.error('Export failed', e);
    } finally {
      setExporting(false);
    }
  };

  const handleImportClick = () => {
    setImportResult(null);
    importInputRef.current?.click();
  };

  const handleImportFile = async (e: ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    // Always clear the input so picking the same file twice still triggers onChange.
    e.target.value = '';
    if (!file) return;
    setImporting(true);
    setImportResult(null);
    try {
      const text = await file.text();
      let payload: unknown;
      try {
        payload = JSON.parse(text);
      } catch {
        // We can't even parse the file locally — it's a corrupted/unsupported file.
        setImportResult({ kind: 'error', category: 'CORRUPTED_FILE', detail: 'The file is not valid JSON.' });
        return;
      }
      const summary: ImportSummary = await importAccount(payload);
      setImportResult({ kind: 'success', summary });
    } catch (err: unknown) {
      console.error('Import failed', err);
      setImportResult({ kind: 'error', ...categorizeImportError(err) });
    } finally {
      setImporting(false);
    }
  };

  const handleTaskImportClick = (source: TaskImportSource) => {
    setImportResult(null);
    setTaskImportFormat(source.format);
    const input = taskImportInputRef.current;
    if (!input) return;
    // Set directly: the picker opens before a re-render could pass it as a prop.
    input.accept = source.accept;
    input.click();
  };

  const handleTaskImportFile = (e: ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    e.target.value = '';
    if (!file) return;
    if (file.size > TASK_IMPORT_MAX_FILE_BYTES) {
      // Refused before uploading: the server would only say the same after the whole upload.
      setImportResult({ kind: 'taskImportError', category: 'FILE_TOO_LARGE' });
      return;
    }
    setTaskImport({ file, format: taskImportFormat });
  };

  const handleTasksImported = (report: TaskImportReport) => {
    setTaskImport(null);
    setImportResult({ kind: 'tasksImported', report });
  };

  const handleTaskImportFailed = (error: { category: TaskImportErrorCategory; detail?: string }) => {
    setTaskImport(null);
    setImportResult({ kind: 'taskImportError', ...error });
  };

  const handleImportResultClose = () => {
    const result = importResult;
    setImportResult(null);
    if (result?.kind === 'tasksImported' && result.report.boardId) {
      try {
        localStorage.setItem(ACTIVE_BOARD_KEY, result.report.boardId);
      } catch {
        /* the reload still shows the new board in the board list */
      }
    }
    // Hard reload so the rest of the app re-fetches against the freshly populated account.
    if (result?.kind === 'success' || result?.kind === 'tasksImported') window.location.reload();
  };

  const handleDeleteConfirmed = async () => {
    setDeleting(true);
    try {
      await deleteAccount();
      onAccountDeleted();
    } catch (e) {
      console.error('Account deletion failed', e);
      setDeleting(false);
      onDeleteConfirmChange(false);
    }
  };

  return (
    <>
      <div className="field">
        <label className="field__label">{t('settingsModal.data.exportImport')}</label>
        <p className="settings-hint">{t('settingsModal.data.exportImportHint')}</p>
        <div className={styles.inlineRow}>
          <button type="button" className="btn btn--ghost" onClick={handleExport} disabled={busy}>
            {exporting ? t('settingsModal.general.exporting') : t('settingsModal.general.exportData')}
          </button>
          <button type="button" className="btn btn--ghost" onClick={handleImportClick} disabled={busy}>
            {importing ? t('settingsModal.general.importing') : t('settingsModal.general.importData')}
          </button>
          <input
            ref={importInputRef}
            type="file"
            accept="application/json"
            style={{ display: 'none' }}
            onChange={handleImportFile}
          />
        </div>
      </div>

      <div className="field">
        <label className="field__label">{t('settingsModal.data.importFromApp')}</label>
        <p className="settings-hint">{t('settingsModal.data.importFromAppHint')}</p>
        <div className={styles.inlineRow}>
          {TASK_IMPORT_SOURCES.map(source => (
            <button
              key={source.format}
              type="button"
              className="btn btn--ghost"
              onClick={() => handleTaskImportClick(source)}
              disabled={busy}
            >
              {t('settingsModal.data.importFrom', { app: source.app })}
            </button>
          ))}
          <input
            ref={taskImportInputRef}
            type="file"
            style={{ display: 'none' }}
            onChange={handleTaskImportFile}
          />
        </div>
        {TASK_IMPORT_SOURCES.map(source => (
          <p key={source.format} className="settings-hint">
            <a className="link-btn" href={source.exportHelpUrl} target="_blank" rel="noopener noreferrer">
              {t('settingsModal.data.exportHelp', { app: source.app })}
            </a>
          </p>
        ))}
      </div>

      <div className="danger-zone">
        <p className="danger-zone__label">{t('settingsModal.general.dangerZone')}</p>
        <div className="danger-zone__actions">
          {deleteConfirm ? (
            <div className="danger-zone__confirm">
              <span className="danger-zone__confirm-text">{t('settingsModal.general.deleteWarning')}</span>
              <button type="button" className="btn btn--danger-solid" onClick={handleDeleteConfirmed} disabled={deleting}>
                {deleting ? t('settingsModal.general.deleting') : t('settingsModal.general.confirmDelete')}
              </button>
              <button type="button" className="btn btn--ghost" onClick={() => onDeleteConfirmChange(false)} disabled={deleting}>
                {t('settingsModal.general.cancel')}
              </button>
            </div>
          ) : (
            <button type="button" className="btn btn--danger" onClick={() => onDeleteConfirmChange(true)} disabled={busy}>
              {t('settingsModal.general.deleteAccount')}
            </button>
          )}
        </div>
      </div>
      {taskImport && (
        <TaskImportDialog
          file={taskImport.file}
          format={taskImport.format}
          onImported={handleTasksImported}
          onFailed={handleTaskImportFailed}
          onClose={() => setTaskImport(null)}
        />
      )}
      <ImportResultDialog result={importResult} onClose={handleImportResultClose} />
    </>
  );
}
