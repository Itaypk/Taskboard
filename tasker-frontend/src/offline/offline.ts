import { useSyncExternalStore } from 'react';

/**
 * Read-only offline access (issue #451): the client half of `public/sw.js`.
 *
 * The service worker answers a short list of signed-in reads from its last copy when the network
 * is gone, stamping them with SNAPSHOT_HEADER. `api.ts` reports every response and network failure
 * here, and the board shows the resulting status (and reloads its data once the network is back).
 *
 * Imported by the eager `api.ts` / `AuthContext`, so keep it dependency-free.
 */

/** Set by `public/sw.js` on responses served from its cache: when that copy was taken, epoch ms. */
export const SNAPSHOT_HEADER = 'X-Backlog-Snapshot-At';

export type OfflineStatus =
    | { offline: false }
    /** `snapshotAt` is the oldest snapshot served since going offline; null when none was. */
    | { offline: true; snapshotAt: number | null };

const ONLINE: OfflineStatus = { offline: false };
let status: OfflineStatus = ONLINE;
const listeners = new Set<() => void>();

function sameStatus(a: OfflineStatus, b: OfflineStatus): boolean {
    if (!a.offline || !b.offline) return a.offline === b.offline;
    return a.snapshotAt === b.snapshotAt;
}

function update(next: OfflineStatus): void {
    if (sameStatus(status, next)) return;
    status = next;
    listeners.forEach(listener => listener());
}

/** Every response from our own server: a live one means we're online, a snapshot that we aren't. */
export function noteResponse(response: Response): void {
    const snapshotAt = Number(response.headers.get(SNAPSHOT_HEADER));
    if (!(snapshotAt > 0)) {
        update(ONLINE);
        return;
    }
    const previous = status.offline ? status.snapshotAt : null;
    update({ offline: true, snapshotAt: previous === null ? snapshotAt : Math.min(previous, snapshotAt) });
}

/** A request that never reached the server (and had no snapshot to fall back on). */
export function noteNetworkFailure(): void {
    if (!status.offline) update({ offline: true, snapshotAt: null });
}

export function getOfflineStatus(): OfflineStatus {
    return status;
}

function subscribe(listener: () => void): () => void {
    listeners.add(listener);
    return () => listeners.delete(listener);
}

export function useOfflineStatus(): OfflineStatus {
    return useSyncExternalStore(subscribe, getOfflineStatus);
}

/** Test-only: back to the initial state between tests. */
export function resetOfflineStatus(): void {
    status = ONLINE;
}

const CACHE_PREFIX = 'backlog-';

/**
 * Installs the service worker. Called once the visitor is known to be signed in, so an anonymous
 * visit never gets one. Production builds only: the Vite dev server has no `/sw.js` worth caching.
 */
export function enableOfflineAccess(): void {
    if (!import.meta.env.PROD || !('serviceWorker' in navigator)) return;
    navigator.serviceWorker.register('/sw.js').catch(e => console.warn('Offline access unavailable', e));
}

/**
 * Re-requests, through a service worker that just took over, the build's assets this page already
 * loaded before it did (the board chunk, fonts), so it keeps them for the next offline launch.
 * They come from the HTTP cache, so this costs no download.
 */
export function primeOfflineAssets(): void {
    for (const entry of performance.getEntriesByType('resource')) {
        const url = new URL(entry.name);
        if (url.origin === location.origin && url.pathname.startsWith('/assets/')) {
            fetch(url).catch(() => { /* kept on its next load instead */ });
        }
    }
}

/**
 * Removes the service worker and every copy it kept. On sign-out and whenever the session turns
 * out to be over: the cached reads are task content in plaintext, so they leave with the session.
 */
export async function disableOfflineAccess(): Promise<void> {
    try {
        if ('serviceWorker' in navigator) {
            const registrations = await navigator.serviceWorker.getRegistrations();
            await Promise.all(registrations.map(r => r.unregister()));
        }
        if ('caches' in window) {
            const names = await caches.keys();
            await Promise.all(names.filter(n => n.startsWith(CACHE_PREFIX)).map(n => caches.delete(n)));
        }
    } catch (e) {
        console.warn('Failed to clear offline copy', e);
    }
}
