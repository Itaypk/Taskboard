import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { Board } from '../api';
import styles from './BrandBoard.module.css';
import { useBranding, usePublicConfig } from '../publicConfig';
import { boardAiAccess } from '../boardAi';
import { isSearchHotkey } from '../searchHotkey';

interface BrandBoardProps {
  boards: Board[];
  activeBoardId: string | null;
  onSwitch: (boardId: string) => void;
  /** Opens the search over every board. */
  onSearch: () => void;
  onCreate: () => void;
  /** Opens the unified board settings dialog (rename, mascot, members, delete). */
  onOpenSettings: () => void;
  /** Opens the duplicate-board dialog for the active board. */
  onDuplicate: () => void;
  /** Opens the export dialog on the active board. */
  onExport: () => void;
  /** The menu is opening: a chance to refresh the task counts it shows. */
  onOpen: () => void;
  /** Brand wordmark shown on the Dymo tape. */
  brandName?: string;
}

const isShared = (board: Board) => board.memberCount > 1;

/** Two people for a shared board, a lock for a private one: one person is too easy to mistake for two at this size. */
function SharingIcon({ shared }: { shared: boolean }) {
  return (
    <svg className={styles.sharingIcon} width="15" height="13" viewBox="0 0 15 13" fill="none" stroke="currentColor" strokeWidth="1.4" strokeLinecap="round" aria-hidden>
      {shared ? (
        <>
          <circle cx="5.5" cy="3.7" r="2.4" />
          <path d="M1 11.7c0-2.6 2-4.2 4.5-4.2s4.5 1.6 4.5 4.2" />
          <path d="M10 1.5a2.4 2.4 0 0 1 0 4.4M11.7 7.9c1.4.6 2.3 1.9 2.3 3.8" />
        </>
      ) : (
        <>
          <rect x="3" y="5.5" width="9" height="6.5" rx="1.3" />
          <path d="M5 5.5V3.8a2.5 2.5 0 0 1 5 0v1.7" />
        </>
      )}
    </svg>
  );
}

/**
 * Compact board label for the mobile header, where the full name would push the action buttons
 * onto a second row. First letters of the first two words ("My tasks" → "MT"), or the first two
 * letters of a single-word name ("Work" → "WO").
 */
function boardInitials(name: string | undefined): string {
  if (!name) return '—';
  const words = name.trim().split(/\s+/).filter(w => /[\p{L}\p{N}]/u.test(w[0] ?? ''));
  if (words.length === 0) return name.trim().slice(0, 2).toUpperCase() || '—';
  if (words.length === 1) return words[0].slice(0, 2).toUpperCase();
  return (words[0][0] + words[1][0]).toUpperCase();
}

/** On a shared board that AI may read. */
function AiIcon() {
  return (
    <svg className={styles.aiIcon} width="13" height="13" viewBox="0 0 13 13" fill="currentColor" aria-hidden>
      <path d="M5.2 1.6c.5 2.7 1.4 3.6 4.1 4.1-2.7.5-3.6 1.4-4.1 4.1-.5-2.7-1.4-3.6-4.1-4.1 2.7-.5 3.6-1.4 4.1-4.1Z" />
      <path d="M10.2 7.8c.25 1.3.7 1.75 2 2-1.3.25-1.75.7-2 2-.25-1.3-.7-1.75-2-2 1.3-.25 1.75-.7 2-2Z" />
    </svg>
  );
}

function ChevronIcon() {
  return (
    <svg className={styles.chev} width="12" height="12" viewBox="0 0 12 12" fill="none" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" aria-hidden>
      <path d="M3 4.5L6 7.5L9 4.5" />
    </svg>
  );
}

function SearchIcon() {
  return (
    <svg className={styles.searchIcon} width="14" height="14" viewBox="0 0 14 14" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" aria-hidden>
      <circle cx="6" cy="6" r="4" />
      <path d="M9 9l3.5 3.5" />
    </svg>
  );
}

/**
 * Brand + board switcher fused into one header unit: the Backlog.fyi tape with
 * the active board name as a paper tag pinned beside it, the tag itself being
 * the switcher trigger. Replaces BOTH the standalone `<span className="logo-tape">`
 * and `<BoardSwitcher>`.
 *
 * The two sit side by side so the unit stays a single row (no header-height
 * growth). On mobile the tape is hidden and the tag stands alone, freeing the
 * top row for the action buttons. The tag name is width-capped + ellipsized so
 * a long board name can never push the buttons onto a second row.
 *
 * behavior (outside-click + Escape to close, radio menu of boards plus manage
 * actions) is unchanged from the original BoardSwitcher.
 */
export function BrandBoard({
  boards,
  activeBoardId,
  onSwitch,
  onSearch,
  onCreate,
  onOpenSettings,
  onDuplicate,
  onExport,
  onOpen,
  brandName,
}: BrandBoardProps) {
  const { t } = useTranslation();
  const branding = useBranding();
  const { ai: instanceAi } = usePublicConfig();
  const tapeName = brandName ?? branding.name;
  const [open, setOpen] = useState(false);
  const wrapRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!open) return;
    // The search opens over the menu, which would still be there once it closes.
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape' || isSearchHotkey(e)) setOpen(false); };
    const onClick = (e: MouseEvent) => {
      if (wrapRef.current && !wrapRef.current.contains(e.target as Node)) setOpen(false);
    };
    window.addEventListener('keydown', onKey);
    window.addEventListener('mousedown', onClick);
    return () => {
      window.removeEventListener('keydown', onKey);
      window.removeEventListener('mousedown', onClick);
    };
  }, [open]);

  const activeBoard = boards.find(b => b.id === activeBoardId);
  const membersLabel = (board: Board) =>
    isShared(board) ? t('brandBoard.members', { count: board.memberCount }) : t('brandBoard.private');
  const aiOn = (board: Board) => boardAiAccess(board, instanceAi) !== 'none';
  // Shared boards only: on a private one, the user's own settings already say it.
  const aiLabel = (board: Board) => isShared(board) ? [t(aiOn(board) ? 'brandBoard.aiOn' : 'brandBoard.aiOff')] : [];
  // Spells out what the icon, the bare number and being listed first stand for.
  const describe = (board: Board) => [
    board.name,
    ...(board.isDefault && boards.length > 1 ? [t('brandBoard.defaultBoard')] : []),
    membersLabel(board),
    ...aiLabel(board),
    ...(board.openTaskCount != null ? [t('brandBoard.openTasks', { count: board.openTaskCount })] : []),
  ].join(', ');
  const toggle = () => {
    if (!open) onOpen();
    setOpen(!open);
  };
  const run = (action: () => void) => { setOpen(false); action(); };

  return (
    <div className={styles.brand} ref={wrapRef}>
      <span className={`logo-tape ${styles.tape}`}>{tapeName}</span>

      <div className={styles.switcher}>
        <button
          type="button"
          className={styles.label}
          onClick={toggle}
          aria-haspopup="menu"
          aria-expanded={open}
          aria-label={activeBoard ? t('brandBoard.currentBoard', { name: activeBoard.name }) : t('brandBoard.switchBoard')}
          title={activeBoard ? [activeBoard.name, membersLabel(activeBoard), ...aiLabel(activeBoard)].join(', ') : t('brandBoard.switchBoard')}
        >
          {activeBoard && isShared(activeBoard) && <SharingIcon shared />}
          <span className={styles.labelName}>{activeBoard?.name ?? t('brandBoard.boardFallback')}</span>
          <span className={styles.labelInitials} aria-hidden>{boardInitials(activeBoard?.name)}</span>
          {activeBoard && isShared(activeBoard) && aiOn(activeBoard) && <AiIcon />}
          <ChevronIcon />
        </button>

        {open && (
          <ul className={styles.menu} role="menu">
            <li role="none">
              <button
                type="button"
                role="menuitem"
                className={styles.item}
                onClick={() => run(onSearch)}
                aria-keyshortcuts="/ Control+K Meta+K"
              >
                <SearchIcon />
                {t('brandBoard.searchTasks')}
                <kbd className={styles.hotkey} aria-hidden>/</kbd>
              </button>
            </li>
            <li className={styles.divider} role="separator" />
            {boards.map(board => (
              <li key={board.id} role="none">
                <button
                  type="button"
                  role="menuitemradio"
                  aria-checked={board.id === activeBoardId}
                  className={`${styles.item} ${board.id === activeBoardId ? styles.itemActive : ''}`}
                  onClick={() => run(() => onSwitch(board.id))}
                  aria-label={describe(board)}
                  title={describe(board)}
                >
                  <SharingIcon shared={isShared(board)} />
                  <span className={styles.itemName}>{board.name}</span>
                  {board.openTaskCount != null && <span className={styles.itemCount}>{board.openTaskCount}</span>}
                </button>
              </li>
            ))}
            <li className={styles.divider} role="separator" />
            <li role="none">
              <button type="button" role="menuitem" className={styles.item} onClick={() => run(onOpenSettings)}>
                {t('brandBoard.boardSettings')}
                {activeBoard && isShared(activeBoard) && (
                  <span className={styles.aiState}>{aiOn(activeBoard) && <AiIcon />}{aiLabel(activeBoard)}</span>
                )}
              </button>
            </li>
            <li role="none">
              <button type="button" role="menuitem" className={styles.item} onClick={() => run(onDuplicate)}>{t('brandBoard.duplicateBoard')}</button>
            </li>
            <li role="none">
              <button type="button" role="menuitem" className={styles.item} onClick={() => run(onExport)}>{t('brandBoard.exportBoard')}</button>
            </li>
            <li role="none">
              <button type="button" role="menuitem" className={styles.item} onClick={() => run(onCreate)}>{t('brandBoard.newBoard')}</button>
            </li>
          </ul>
        )}
      </div>
    </div>
  );
}
