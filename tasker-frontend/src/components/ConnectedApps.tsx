import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ApiError, disconnectConnectedApp, fetchConnectedApps, type ConnectedApp } from '../api';
import styles from './ApiTokens.module.css';
import { HelpTip } from './HelpTip';

function formatDate(iso: string | null): string | null {
    if (!iso) return null;
    const parsed = new Date(iso);
    return Number.isNaN(parsed.getTime()) ? null : parsed.toLocaleDateString();
}

/**
 * AI assistants connected by signing in (OAuth, `docs/MCP-OAUTH.md`), as opposed to API tokens the
 * user pasted somewhere. Connecting happens from the app's side; here the user can only see what's
 * connected and cut it off. Ended connections stay listed for a week so an app that stopped
 * working explains itself.
 */
export function ConnectedApps() {
    const { t } = useTranslation();
    const [apps, setApps] = useState<ConnectedApp[] | null>(null);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState<string | null>(null);

    useEffect(() => {
        let cancelled = false;
        fetchConnectedApps()
            .then(list => { if (!cancelled) setApps(list); })
            .catch(e => console.error('Failed to load connected apps', e));
        return () => { cancelled = true; };
    }, []);

    const nameOf = (app: ConnectedApp) => app.clientName || t('connectPage.unnamedApp');

    const handleDisconnect = async (app: ConnectedApp) => {
        // An ended connection grants nothing any more, so removing it needs no confirmation.
        if (!app.endedAt && !window.confirm(t('connectedApps.confirmDisconnect', { name: nameOf(app) }))) return;
        setBusy(true);
        setError(null);
        try {
            await disconnectConnectedApp(app.id);
            setApps(current => (current ?? []).filter(item => item.id !== app.id));
        } catch (e) {
            if (!(e instanceof ApiError && e.status === 401)) {
                setError(t('connectedApps.errors.disconnectFailed'));
            }
        } finally {
            setBusy(false);
        }
    };

    const details = (app: ConnectedApp): string[] => {
        const parts = [
            app.clientHost ?? (app.localApp ? t('connectedApps.localApp') : null),
            t(`apiTokens.scopes.${app.scope}`),
            t('connectedApps.connectedOn', { date: formatDate(app.connectedAt) }),
        ];
        const ended = formatDate(app.endedAt);
        if (ended) {
            parts.push(t('connectedApps.endedOn', { date: ended }));
        } else {
            const lastUsed = formatDate(app.lastUsedAt);
            parts.push(lastUsed ? t('apiTokens.lastUsed', { date: lastUsed }) : t('apiTokens.neverUsed'));
        }
        return parts.filter((part): part is string => !!part);
    };

    return (
        <div className="field">
            <label className="field__label">
                {t('connectedApps.label')}
                <HelpTip text={t('connectedApps.hint')} />
            </label>

            <ul className={styles.list}>
                {apps?.map(app => (
                    <li key={app.id} className={app.endedAt ? `${styles.token} ${styles.expired}` : styles.token}>
                        <div className={styles.tokenMeta}>
                            <span className={styles.tokenName}>{nameOf(app)}</span>
                            <span className={styles.tokenDetail}>{details(app).join(' · ')}</span>
                        </div>
                        <button
                            type="button"
                            className="btn btn--ghost"
                            onClick={() => handleDisconnect(app)}
                            disabled={busy}
                        >
                            {app.endedAt ? t('connectedApps.remove') : t('connectedApps.disconnect')}
                        </button>
                    </li>
                ))}
                {apps?.length === 0 && <li className="settings-hint">{t('connectedApps.none')}</li>}
            </ul>

            {error && <p className="settings-error">{error}</p>}
        </div>
    );
}
