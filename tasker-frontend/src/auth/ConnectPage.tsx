import { useEffect, useState } from 'react';
import { Trans, useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { useAuth } from './AuthContext';
import { LoginPage } from './LoginPage';
import { answerOAuthConsent, fetchOAuthConsent, type OAuthConsentDetails, type OAuthScope } from '../api';
import layout from './LoginPage.module.css';
import card from './EmailLoginConfirmPage.module.css';
import styles from './ConnectPage.module.css';
import { Arrow } from '../components/Arrow';
import { useBranding } from '../publicConfig';
import { authorizationNext, leavePage, SCOPES } from './connectFlow';

type DetailsState =
    | { phase: 'loading' }
    | { phase: 'gone' }
    | { phase: 'ready'; details: OAuthConsentDetails };

/** The user's answer: still choosing, on its way to the app, or refused by the server (expired). */
type AnswerState = 'idle' | 'sending' | 'failed';

/**
 * `/connect`: the browser's part of connecting an AI app to the account over OAuth (#379,
 * docs/MCP-OAUTH.md). Two steps share the route:
 *
 * - `?next=/oauth2/authorize?…`: the authorization endpoint sent a signed-out browser here. Signing
 *   in goes back to that URL (Google, Telegram and the magic link follow `next` themselves; after a
 *   password or demo sign-in this page does).
 * - `?client_id=…&state=…`: the authorization endpoint asks for consent. The answer is posted back
 *   to it, which says where to send the browser next (see `answerOAuthConsent`).
 * - `?error=…`: the authorization endpoint refused a request it can't send back to the app (an
 *   unknown client, an unregistered redirect address), so the user is told here instead.
 */
export function ConnectPage() {
    const { state: auth } = useAuth();
    const params = new URLSearchParams(window.location.search);
    const next = authorizationNext(params.get('next'));
    const clientId = params.get('client_id');
    const consentState = params.get('state');
    const error = params.get('error');

    useEffect(() => {
        if (next && auth.status === 'authenticated') leavePage.replace(next);
    }, [next, auth.status]);

    if (error) return <Frame><Refused reason={error === 'unknown_client' ? 'unknownClient' : 'invalidRequest'} /></Frame>;
    if (next) {
        return auth.status === 'unauthenticated' ? <LoginPage next={next} connecting /> : <Waiting />;
    }
    if (!clientId || !consentState || auth.status === 'unauthenticated') {
        return <Frame><Gone /></Frame>;
    }
    if (auth.status === 'loading') return <Waiting />;
    return <Consent clientId={clientId} state={consentState} />;
}

function Frame({ children }: { children: React.ReactNode }) {
    const { name: appName } = useBranding();
    return (
        <div className={layout.page}>
            <header className={layout.nav}>
                <div className={layout.brand}>
                    <span className={layout.logoWrap}>
                        <span className="logo-tape">{appName}</span>
                        <span className={layout.beta}>beta</span>
                    </span>
                </div>
            </header>
            <div className={layout.stage}>{children}</div>
        </div>
    );
}

function Waiting() {
    const { t } = useTranslation();
    return (
        <Frame>
            <div className={card.card} aria-live="polite">
                <div className={card.dots} aria-label={t('connectPage.loading')}><span /><span /><span /></div>
            </div>
        </Frame>
    );
}

/** An expired, finished or someone else's request: there's nothing to approve here any more. */
function Gone() {
    const { t } = useTranslation();
    return <Dead title={t('connectPage.gone.title')} body={t('connectPage.gone.body')} />;
}

/** A request the server refused before it got to consent, with no way to tell the app. */
function Refused({ reason }: { reason: 'unknownClient' | 'invalidRequest' }) {
    const { t } = useTranslation();
    const { name: appName } = useBranding();
    return <Dead title={t(`connectPage.error.${reason}.title`)} body={t(`connectPage.error.${reason}.body`, { appName })} />;
}

function Dead({ title, body }: { title: string; body: string }) {
    const { t } = useTranslation();
    const { name: appName } = useBranding();
    return (
        <div className={card.card} aria-live="polite">
            <div className={card.cardTag}>{t('connectPage.tag')}</div>
            <h1 className={card.cardH}>{title}</h1>
            <p className={card.cardBody}>{body}</p>
            <Link to="/" className={card.backLink}><Arrow direction="back" /> {t('connectPage.backHome', { appName })}</Link>
        </div>
    );
}

function Consent({ clientId, state }: { clientId: string; state: string }) {
    const { t } = useTranslation();
    const { name: appName } = useBranding();
    const [details, setDetails] = useState<DetailsState>({ phase: 'loading' });
    const [scope, setScope] = useState<OAuthScope>('read');
    const [answer, setAnswer] = useState<AnswerState>('idle');

    useEffect(() => {
        fetchOAuthConsent(state)
            .then(d => {
                setDetails({ phase: 'ready', details: d });
                setScope(d.requestedScope);
            })
            .catch(() => setDetails({ phase: 'gone' }));
    }, [state]);

    if (details.phase === 'loading') return <Waiting />;
    if (details.phase === 'gone' || answer === 'failed') return <Frame><Gone /></Frame>;

    // Allowing sends the chosen scope; denying sends none, and the server then tells the app `access_denied`.
    const respond = (granted?: OAuthScope) => {
        setAnswer('sending');
        answerOAuthConsent(clientId, state, granted)
            .then(redirect => leavePage.assign(redirect))
            .catch(() => setAnswer('failed'));
    };
    const sending = answer === 'sending';

    const d = details.details;
    const clientName = d.clientName ?? t('connectPage.unnamedApp');
    const offered = SCOPES.slice(0, SCOPES.indexOf(d.requestedScope) + 1);

    // Why this account can't connect an app right now, if so. The server refuses these too.
    const blocked = !d.claimed ? 'unclaimed' : !d.aiEnabled ? 'aiOff' : null;

    const deny = (
        <button type="button" className={styles.denyBtn} disabled={sending} onClick={() => respond()}>{t('connectPage.deny')}</button>
    );

    return (
        <Frame>
            <div className={card.card}>
                <div className={card.cardTag}>{t('connectPage.tag')}</div>
                <h1 className={card.cardH}>{t('connectPage.title', { clientName, appName })}</h1>
                <p className={styles.origin}>
                    {d.localApp
                        ? t('connectPage.fromLocalApp')
                        : <Trans i18nKey="connectPage.fromHost" values={{ host: d.clientHost ?? '' }} components={{ strong: <strong dir="ltr" /> }} />}
                    {d.documentHost && (
                        <>{' '}<Trans i18nKey="connectPage.describedAt" values={{ host: d.documentHost }} components={{ strong: <strong dir="ltr" /> }} /></>
                    )}
                </p>

                {blocked ? (
                    <>
                        <p className={card.cardBody}>{t(`connectPage.${blocked}`, { appName })}</p>
                        {deny}
                        {blocked === 'aiOff'
                            ? <Link to="/settings/ai" className={card.backLink}>{t('connectPage.openAiSettings')} <Arrow direction="forward" /></Link>
                            : <Link to="/" className={card.backLink}><Arrow direction="back" /> {t('connectPage.backHome', { appName })}</Link>}
                    </>
                ) : (
                    <>
                        <p className={card.cardBody}>{t('connectPage.body', { clientName })}</p>
                        <form onSubmit={e => { e.preventDefault(); respond(scope); }}>
                            <fieldset className={styles.scopes}>
                                <legend className={styles.legend}>{t('connectPage.scopeLegend')}</legend>
                                {offered.map(s => (
                                    <label key={s} className={styles.scope}>
                                        <input type="radio" name="scope" value={s} checked={scope === s} onChange={() => setScope(s)} />
                                        <span>
                                            <span className={styles.scopeName}>{t(`apiTokens.scopes.${s}`)}</span>
                                            <span className={styles.scopeHint}>{t(`connectPage.scopeHints.${s}`)}</span>
                                        </span>
                                    </label>
                                ))}
                            </fieldset>
                            <button type="submit" className={card.actionBtn} disabled={sending}>
                                {sending ? <span className={card.spinner} aria-label={t('connectPage.loading')} /> : t('connectPage.allow')}
                            </button>
                        </form>
                        {deny}
                        <p className={styles.fine}>{t('connectPage.revokeHint')}</p>
                    </>
                )}
            </div>
        </Frame>
    );
}
