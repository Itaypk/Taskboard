/**
 * The content page the server rendered into `#root` (`IndexHtmlController` — `/terms`, `/privacy`,
 * `/about`, `/faq`, `/assistants`, `/whats-new`), taken before React replaces it. While the page's chunk loads, its route shows
 * this markup instead of the "Loading…" placeholder, and the page then reuses the text itself rather
 * than fetching it again, so a direct visit renders the text once and makes no extra request.
 */
let captured: { path: string; html: string; body: string | null } | null = null;

/** Call once, before `createRoot` takes over `root`. */
export function capturePrerendered(root: HTMLElement) {
    captured = root.firstElementChild
        ? {
            path: window.location.pathname,
            html: root.innerHTML,
            body: root.querySelector('.content-page .markdown-content')?.innerHTML ?? null,
        }
        : null;
}

/** The server-rendered markup, if it was rendered for `path`. */
export function prerenderedHtml(path: string): string | null {
    return captured?.path === path ? captured.html : null;
}

/** Just the page text (the rendered markdown) of the server-rendered markup, if it was rendered for `path`. */
export function prerenderedBody(path: string): string | null {
    return captured?.path === path ? captured.body : null;
}
