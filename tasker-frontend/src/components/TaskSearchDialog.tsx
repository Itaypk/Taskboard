import { useEffect, useId, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { fetchRecentlyDone, searchTasks, type Board, type TaskSearchHit } from '../api';
import { notePreview } from '../utils';
import { ModalBackdrop } from './ModalBackdrop';
import styles from './TaskSearchDialog.module.css';

/** One letter matches nearly everything, so the search waits for a second. */
const MIN_LENGTH = 2;
const MAX_LENGTH = 200;
const DEBOUNCE_MS = 250;

interface TaskSearchDialogProps {
  /** The user's boards, for naming the one each task is on. */
  boards: Board[];
  onOpenTask: (hit: TaskSearchHit) => void;
  onClose: () => void;
}

const wordsOf = (query: string) => query.toLowerCase().split(/\s+/).filter(Boolean);

/** The part of the note around the first word the title doesn't have; null when the title has them all. */
function snippetFor({ task }: TaskSearchHit, words: string[]): string | null {
  const title = task.title.toLowerCase();
  const missing = words.filter(w => !title.includes(w));
  if (missing.length === 0 || !task.description) return null;
  const note = notePreview(task.description);
  const at = Math.max(0, note.toLowerCase().indexOf(missing[0]));
  const start = at > 40 ? note.indexOf(' ', at - 40) + 1 : 0;
  return `${start > 0 ? '…' : ''}${note.slice(start, start + 160)}`;
}

function Highlighted({ text, words }: { text: string; words: string[] }) {
  if (words.length === 0) return text;
  const pattern = words.map(w => w.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')).join('|');
  // Splitting on a captured group puts the matches at the odd indexes.
  return text.split(new RegExp(`(${pattern})`, 'giu'))
    .map((part, i) => (i % 2 === 1 ? <mark key={i} className={styles.match}>{part}</mark> : part));
}

/**
 * Searches the user's tasks on every board, done and archived ones included (#236). Rendered only
 * while open. Before anything is typed it lists the tasks finished last, often the one looked for.
 */
export function TaskSearchDialog({ boards, onOpenTask, onClose }: TaskSearchDialogProps) {
  const { t } = useTranslation();
  const [query, setQuery] = useState('');
  const [recent, setRecent] = useState<TaskSearchHit[]>([]);
  // What the last finished search was for; the old results stay up until the next ones arrive.
  const [found, setFound] = useState<{ query: string; hits: TaskSearchHit[]; truncated: boolean; failed: boolean } | null>(null);
  const [active, setActive] = useState(0);
  const inputRef = useRef<HTMLInputElement>(null);
  const activeRef = useRef<HTMLLIElement>(null);
  const listId = useId();

  const wanted = query.trim();
  const searching = wanted.length >= MIN_LENGTH;
  const words = searching && found ? wordsOf(found.query) : [];
  const hits = searching ? found?.hits ?? [] : recent;
  const settled = searching && found?.query === wanted;

  useEffect(() => { inputRef.current?.focus(); }, []);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);

  useEffect(() => {
    let cancelled = false;
    fetchRecentlyDone()
      .then(loaded => { if (!cancelled) setRecent(loaded); })
      .catch(e => console.error('Failed to load recently done tasks', e));
    return () => { cancelled = true; };
  }, []);

  useEffect(() => {
    if (!searching) return;
    let cancelled = false;
    const timer = setTimeout(() => {
      searchTasks(wanted)
        .then(result => ({ query: wanted, ...result, failed: false }))
        .catch(e => {
          console.error('Task search failed', e);
          return { query: wanted, hits: [], truncated: false, failed: true };
        })
        .then(result => {
          if (cancelled) return;
          setFound(result);
          setActive(0);
        });
    }, DEBOUNCE_MS);
    return () => { cancelled = true; clearTimeout(timer); };
  }, [wanted, searching]);

  useEffect(() => { activeRef.current?.scrollIntoView?.({ block: 'nearest' }); }, [active]);

  const handleKeyDown = (e: React.KeyboardEvent) => {
    if (e.nativeEvent.isComposing || hits.length === 0) return;
    if (e.key === 'ArrowDown') setActive(i => (i + 1) % hits.length);
    else if (e.key === 'ArrowUp') setActive(i => (i - 1 + hits.length) % hits.length);
    // While newer results are on their way, the highlighted task isn't an answer to what was typed.
    else if (e.key === 'Enter') { if (!searching || settled) onOpenTask(hits[active]); }
    else return;
    e.preventDefault();
  };

  const message = !searching
    ? (recent.length > 0 ? null : t('taskSearch.hint'))
    : !settled
      ? (found ? null : t('taskSearch.searching'))
      : found?.failed
        ? t('taskSearch.failed')
        : hits.length === 0
          ? t('taskSearch.noResults')
          : found?.truncated ? t('taskSearch.truncated', { shown: hits.length }) : null;

  return (
    <ModalBackdrop className={`modal-overlay modal-overlay--top modal-overlay--open ${styles.overlay}`} onDismiss={onClose}>
      <div className={`modal ${styles.dialog}`} role="dialog" aria-modal="true" aria-label={t('taskSearch.title')}>
        <div className={styles.header}>
          <input
            ref={inputRef}
            type="text"
            role="combobox"
            className={`field__input ${styles.input}`}
            value={query}
            maxLength={MAX_LENGTH}
            placeholder={t('taskSearch.placeholder')}
            aria-label={t('taskSearch.title')}
            aria-autocomplete="list"
            aria-expanded={hits.length > 0}
            aria-controls={listId}
            aria-activedescendant={hits.length > 0 ? `${listId}-${active}` : undefined}
            autoComplete="off"
            enterKeyHint="search"
            onChange={e => { setQuery(e.target.value); setActive(0); }}
            onKeyDown={handleKeyDown}
          />
          <button type="button" className="drawer__close" onClick={onClose} aria-label={t('taskSearch.close')}>×</button>
        </div>
        <div className={styles.results}>
          {!searching && recent.length > 0 && <p className={styles.heading}>{t('taskSearch.recent')}</p>}
          <ul
            id={listId}
            className={styles.list}
            role="listbox"
            aria-label={searching ? t('taskSearch.results') : t('taskSearch.recent')}
          >
            {hits.map((hit, i) => {
              const snippet = snippetFor(hit, words);
              const board = boards.find(b => b.id === hit.boardId)?.name;
              return (
                <li
                  key={hit.task.id}
                  ref={i === active ? activeRef : undefined}
                  id={`${listId}-${i}`}
                  role="option"
                  aria-selected={i === active}
                  className={`${styles.hit} ${i === active ? styles.hitActive : ''}`}
                  onMouseMove={() => { if (i !== active) setActive(i); }}
                  onClick={() => onOpenTask(hit)}
                >
                  <span className={styles.title} dir="auto"><Highlighted text={hit.task.title} words={words} /></span>
                  <span className={styles.meta}>
                    {board && <bdi className={styles.board}>{board}</bdi>}
                    {hit.task.status !== 'todo' && (
                      <span className={styles.status}>{t(`taskSearch.status.${hit.task.status}`)}</span>
                    )}
                  </span>
                  {snippet && <span className={styles.snippet} dir="auto"><Highlighted text={snippet} words={words} /></span>}
                </li>
              );
            })}
          </ul>
          <p className={styles.message} role="status">{message}</p>
        </div>
      </div>
    </ModalBackdrop>
  );
}
