import { useEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { fetchMe } from '../auth/authApi';
import { formatDate, formatTime } from '../i18n/format';
import { dismissToast, notifyToast } from '../toast';
import { getOfflineStatus, primeOfflineAssets, useOfflineStatus } from './offline';

const TOAST_KEY = 'offline';

/** When the offline copy was taken: the time alone today, otherwise with the day. */
export function snapshotLabel(snapshotAt: number, now: number = Date.now()): string {
    const taken = new Date(snapshotAt);
    if (taken.toDateString() === new Date(now).toDateString()) {
        return formatTime(taken, { hour: 'numeric', minute: '2-digit' });
    }
    return formatDate(taken, { weekday: 'short', day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' });
}

/**
 * Keeps a persistent toast up while the app can't reach the server, saying how old the copy on
 * screen is and that changes won't save. Calls `onReload` once a live response arrives, so the
 * board replaces what it painted from the offline copy, and when a service worker takes over the
 * page, so the board's reads go through it once and it has a copy to fall back on.
 */
export function useOfflineNotice(onReload: () => void): void {
    const { t } = useTranslation();
    const status = useOfflineStatus();
    const wasOffline = useRef(false);
    const reload = useRef(onReload);

    useEffect(() => {
        reload.current = onReload;
    }, [onReload]);

    useEffect(() => {
        if (status.offline) {
            wasOffline.current = true;
            notifyToast({
                key: TOAST_KEY,
                durationMs: 0,
                message: status.snapshotAt === null
                    ? t('offline.noConnection')
                    : t('offline.snapshot', { time: snapshotLabel(status.snapshotAt) }),
            });
        } else if (wasOffline.current) {
            wasOffline.current = false;
            dismissToast(TOAST_KEY);
            reload.current();
        }
    }, [status, t]);

    // A worker that just took over (first install on this device, or an update) saw none of the
    // reads that painted the board, so it has no copy yet: load once more, through it.
    useEffect(() => {
        const container = 'serviceWorker' in navigator ? navigator.serviceWorker : null;
        if (!container) return;
        const onTakeover = () => {
            // `/me` too: offline, without it the app would open on the landing page.
            fetchMe().catch(() => { /* the next load takes it */ });
            primeOfflineAssets();
            reload.current();
        };
        container.addEventListener('controllerchange', onTakeover);
        return () => container.removeEventListener('controllerchange', onTakeover);
    }, []);

    // The browser's "online" is only a hint, so it just prompts one live request (which settles the
    // status either way) rather than waiting for the board's next one-minute sync poll.
    useEffect(() => {
        const onOnline = () => {
            if (getOfflineStatus().offline) fetchMe().catch(() => { /* still offline */ });
        };
        window.addEventListener('online', onOnline);
        return () => window.removeEventListener('online', onOnline);
    }, []);
}
