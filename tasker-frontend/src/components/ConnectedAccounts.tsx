import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useAuth } from '../auth/AuthContext';
import {
    fetchIdentities,
    fetchMe,
    fetchTelegramBot,
    unlinkIdentity,
    GOOGLE_LINK_URL,
    TELEGRAM_LINK_URL,
    type LinkedIdentity,
} from '../auth/authApi';
import { ApiError } from '../api';
import { useBranding, usePublicConfig } from '../publicConfig';

const PROVIDER_LABEL_KEYS: Record<string, string> = {
    telegram: 'connectedAccounts.providers.telegram',
    email: 'connectedAccounts.providers.email',
    google: 'connectedAccounts.providers.google',
    local: 'connectedAccounts.providers.local',
};

// Operator-configured logins: the server refuses to unlink them (the next password login would
// just provision a fresh account), so the button stays disabled with an explanation.
const OPERATOR_MANAGED = new Set(['local']);

// Surfaced after the Telegram link redirect lands back on /settings?telegramLink=<code>.
// `success` is absent deliberately — it gets the "open the chat" panel below, not an error line.
const LINK_ERROR_KEYS: Record<string, string> = {
    conflict: 'connectedAccounts.linkNotices.conflict',
    exists: 'connectedAccounts.linkNotices.exists',
    failed: 'connectedAccounts.linkNotices.failed',
    unavailable: 'connectedAccounts.linkNotices.unavailable',
};

// The same for the Google round-trip (/settings?googleLink=<code>); its `success` is a plain notice.
const GOOGLE_LINK_KEYS: Record<string, string> = {
    success: 'connectedAccounts.googleLinkNotices.success',
    conflict: 'connectedAccounts.googleLinkNotices.conflict',
    exists: 'connectedAccounts.googleLinkNotices.exists',
    failed: 'connectedAccounts.googleLinkNotices.failed',
    unavailable: 'connectedAccounts.googleLinkNotices.unavailable',
};

const LINK_PARAMS = ['telegramLink', 'googleLink'];

function readLinkCode(): string | null {
    return new URLSearchParams(window.location.search).get('telegramLink');
}

function readGoogleLinkCode(): string | null {
    return new URLSearchParams(window.location.search).get('googleLink');
}

/**
 * "Connected accounts" — the login methods linked to the current user. Lets the user link a
 * Telegram account (via the OIDC redirect flow) and unlink any method, guarded so they can't
 * remove their last way to sign in. Email is linked through the verify-email field above; it
 * appears here once verified. Google links through the same kind of OIDC round-trip as Telegram,
 * minus the bot-chat step.
 *
 * Linking Telegram needs one step the OIDC round-trip cannot do for the user: Telegram refuses to
 * let a bot message anyone who has not written to it first, so a linked-but-never-opened chat is
 * unreachable and the weekly planning conversation silently never arrives. The server tracks
 * whether the chat has been opened (`telegramChatReady` on `/me`), and until it has, this shows an
 * "open the chat" panel — after the link redirect and on every later visit. It re-checks when the
 * tab regains focus, which is when someone comes back from pressing Start in Telegram.
 */
export function ConnectedAccounts() {
    const { t } = useTranslation();
    const { name: appName } = useBranding();
    const config = usePublicConfig();
    const { state: authState, setUser, refresh: refreshUser } = useAuth();
    const chatReady = authState.status === 'authenticated' && authState.user.telegramChatReady;
    const [identities, setIdentities] = useState<LinkedIdentity[] | null>(null);
    const [busy, setBusy] = useState(false);
    const [botUsername, setBotUsername] = useState<string | null>(null);
    // Read once on mount: the effect below scrubs the query string, so a per-render read would
    // come back null and the panel would vanish on the next state change.
    const [linkCode] = useState(readLinkCode);
    const justLinked = linkCode === 'success';
    const initialErrorKey = linkCode && !justLinked ? LINK_ERROR_KEYS[linkCode] ?? LINK_ERROR_KEYS.failed : null;
    const [googleLinkCode] = useState(readGoogleLinkCode);
    const googleJustLinked = googleLinkCode === 'success';
    const googleErrorKey = googleLinkCode && !googleJustLinked
        ? GOOGLE_LINK_KEYS[googleLinkCode] ?? GOOGLE_LINK_KEYS.failed
        : null;
    const [error, setError] = useState<string | null>(() => {
        const key = initialErrorKey ?? googleErrorKey;
        return key ? t(key, { appName }) : null;
    });

    const refresh = useCallback(async () => {
        try {
            setIdentities(await fetchIdentities());
        } catch (e) {
            console.error('Failed to load connected accounts', e);
        }
    }, []);

    // Load once on mount; setState lives in the async continuation, not the effect body.
    useEffect(() => {
        let cancelled = false;
        fetchIdentities()
            .then(ids => { if (!cancelled) setIdentities(ids); })
            .catch(e => console.error('Failed to load connected accounts', e));
        return () => { cancelled = true; };
    }, []);

    // Drop the link notice from the URL so it doesn't survive a refresh.
    useEffect(() => {
        const params = new URLSearchParams(window.location.search);
        if (LINK_PARAMS.some(p => params.has(p))) {
            window.history.replaceState(null, '', window.location.pathname);
        }
    }, []);

    const hasTelegram = identities?.some(i => i.provider === 'telegram') ?? false;
    const hasGoogle = identities?.some(i => i.provider === 'google') ?? false;

    // Only worth a request once there is a chat to point at — an email-only account never needs it.
    const needsBotHandle = config.delivery.telegramBot && (justLinked || hasTelegram);
    useEffect(() => {
        if (!needsBotHandle) return;
        let cancelled = false;
        fetchTelegramBot()
            .then(info => { if (!cancelled) setBotUsername(info.username); })
            .catch(e => console.error('Failed to load Telegram bot handle', e));
        return () => { cancelled = true; };
    }, [needsBotHandle]);

    // Linked (or just now linking) but the bot can't write to them yet. Without a bot there's no chat to open.
    const needsChatOpened = config.delivery.telegramBot && (justLinked || hasTelegram) && !chatReady;
    useEffect(() => {
        if (!needsChatOpened) return;
        const recheck = () => { void refreshUser(); };
        window.addEventListener('focus', recheck);
        return () => window.removeEventListener('focus', recheck);
    }, [needsChatOpened, refreshUser]);

    const botUrl = botUsername ? `https://t.me/${botUsername}` : null;
    const openChatLabel = botUsername
        ? t('connectedAccounts.openTelegramChat', { bot: `@${botUsername}` })
        : null;

    const handleUnlink = async (provider: string) => {
        setBusy(true);
        setError(null);
        try {
            await unlinkIdentity(provider);
            // Refresh both the identity list and the cached user (cleared telegram/email fields).
            await refresh();
            const me = await fetchMe();
            if (me) setUser(me);
        } catch (e) {
            if (e instanceof ApiError && e.status === 409) {
                setError(t('connectedAccounts.errors.lastMethod'));
            } else if (!(e instanceof ApiError && e.status === 401)) {
                setError(t('connectedAccounts.errors.unlinkFailed'));
            }
        } finally {
            setBusy(false);
        }
    };

    const canUnlink = (identities?.length ?? 0) > 1;

    return (
        <div className="field">
            <label className="field__label">{t('connectedAccounts.label')}</label>
            <p className="settings-hint">{t('connectedAccounts.hint')}</p>

            <ul className="connected-accounts">
                {identities?.map(identity => {
                    const managed = OPERATOR_MANAGED.has(identity.provider);
                    return (
                    <li key={identity.provider} className="connected-account">
                        <span className="connected-account__name">
                            {PROVIDER_LABEL_KEYS[identity.provider] ? t(PROVIDER_LABEL_KEYS[identity.provider]) : identity.provider}
                        </span>
                        <button
                            type="button"
                            className="btn btn--ghost connected-account__action"
                            onClick={() => handleUnlink(identity.provider)}
                            disabled={busy || !canUnlink || managed}
                            title={managed
                                ? t('connectedAccounts.managedByOperator')
                                : canUnlink ? undefined : t('connectedAccounts.linkAnotherFirst')}
                        >
                            {t('connectedAccounts.unlink')}
                        </button>
                    </li>
                    );
                })}
                {identities?.length === 0 && (
                    <li className="settings-hint">{t('connectedAccounts.none')}</li>
                )}
            </ul>

            {config.login.telegram && !hasTelegram && !justLinked && (
                <a className="btn btn--ghost" href={TELEGRAM_LINK_URL}>
                    {t('connectedAccounts.linkTelegram')}
                </a>
            )}

            {config.login.google && !hasGoogle && identities != null && (
                <a className="btn btn--ghost" href={GOOGLE_LINK_URL}>
                    {t('connectedAccounts.linkGoogle')}
                </a>
            )}

            {googleJustLinked && (
                <p className="settings-hint" role="status">{t(GOOGLE_LINK_KEYS.success)}</p>
            )}

            {needsChatOpened && (
                <div className="settings-notice" role="status">
                    <p className="settings-notice__text">{t('connectedAccounts.telegramNextStep')}</p>
                    {botUrl && openChatLabel && (
                        <a className="btn btn--primary" href={botUrl} target="_blank" rel="noreferrer">
                            {openChatLabel}
                        </a>
                    )}
                </div>
            )}

            {/* Once the chat works, a quiet way back to it. */}
            {!needsChatOpened && hasTelegram && botUrl && openChatLabel && (
                <p className="settings-hint">
                    <a href={botUrl} target="_blank" rel="noreferrer">{openChatLabel}</a>
                </p>
            )}

            {error && <p className="settings-error">{error}</p>}
        </div>
    );
}
