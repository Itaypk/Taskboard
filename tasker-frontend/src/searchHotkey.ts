const isTyping = (target: EventTarget | null): boolean =>
  target instanceof HTMLElement && (target.isContentEditable || /^(INPUT|TEXTAREA|SELECT)$/.test(target.tagName));

/**
 * Whether a key press asks for the task search: `/` outside a text field, or Ctrl/Cmd+K anywhere.
 * Ctrl+F is left to the browser, whose find covers what is already on the board.
 */
export function isSearchHotkey(e: KeyboardEvent): boolean {
  if (e.isComposing || e.altKey) return false;
  if (e.ctrlKey || e.metaKey) {
    // On a non-Latin layout (Hebrew, Russian, Arabic) `key` is that script's letter, so go by position.
    return !e.shiftKey && (/^[a-z]$/i.test(e.key) ? e.key.toLowerCase() === 'k' : e.code === 'KeyK');
  }
  // Where `/` sits differs per layout, and on some it needs Shift, so only the character counts.
  return e.key === '/' && !isTyping(e.target);
}
