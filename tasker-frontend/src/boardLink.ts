/**
 * `/?board=<id>` opens the app on that board (the daily digest email links each task this way).
 * Returns the id and drops the parameter from the address bar, so a reload or a bookmark falls back
 * to the last-used board. Whether the user can see that board is the caller's check.
 */
export function takeLinkedBoardId(): string | null {
  const url = new URL(window.location.href);
  const id = url.searchParams.get('board');
  if (id === null) return null;
  url.searchParams.delete('board');
  window.history.replaceState(window.history.state, '', url.pathname + url.search + url.hash);
  return id || null;
}
