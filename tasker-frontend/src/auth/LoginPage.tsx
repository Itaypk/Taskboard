import { useEffect, useRef, useState, type FormEvent, type KeyboardEvent as ReactKeyboardEvent, type ReactNode } from 'react';
import { Trans, useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { ApiError } from '../api';
import { useAuth } from './AuthContext';
import { demoLogin, devLogin, googleLoginUrl, passwordLogin, requestEmailLogin, telegramLoginUrl, type LoginMethod } from './authApi';
import { forgetSignIn, readLastSignIn, type LastSignIn } from './lastSignIn';
import { usePublicConfig, type PublicConfig } from '../publicConfig';
// Imported directly rather than via mascots.ts: Board.tsx and this page are different chunks
// (one eager, one lazy), and any import from that shared module — even a single unrelated
// constant — forces the bundler to hoist the whole file (all three mascots' assets) into this
// page's eager load. Keep these two values in sync with mascots.ts's `pineapple` entry.
import pineappleUrl from '../assets/pineapple.webp';
import pineappleSmUrl from '../assets/pineapple-sm.webp';
import styles from './LoginPage.module.css';
import { Arrow } from '../components/Arrow';
import { GoogleIcon, MailIcon, TelegramIcon } from './loginIcons';
import { ModalBackdrop } from '../components/ModalBackdrop';

// This mascot's own rendered width at each `.pineapple-pet` breakpoint (index.css) — see the
// `sizes` doc on mascots.ts's Mascot interface for why this must be pineapple's own aspect ratio,
// not a value shared with the other mascots.
const PINEAPPLE_SIZES = '(max-width: 600px) 103px, (max-width: 820px) 150px, 196px';

// The Telegram and Google OIDC callbacks redirect back here with a notice code if login didn't
// complete; `unavailable`, `closed` and Google's `emailConflict` map to their own copy, every other
// value degrades to the generic "failed" message.
function readLoginNoticeKey(): string | null {
    const params = new URLSearchParams(window.location.search);
    const telegram = params.get('telegramLogin');
    if (telegram) {
        if (telegram === 'unavailable') return 'login.notices.telegramUnavailable';
        if (telegram === 'closed') return 'login.notices.registrationClosed';
        return 'login.notices.telegramFailed';
    }
    const google = params.get('googleLogin');
    if (google) {
        if (google === 'unavailable') return 'login.notices.googleUnavailable';
        if (google === 'closed') return 'login.notices.registrationClosed';
        if (google === 'emailConflict') return 'login.notices.googleEmailConflict';
        return 'login.notices.googleFailed';
    }
    return null;
}

/** `/?login=password` opens the password form even where the instance doesn't list it (`TASKER_LOCAL_USERS_LISTED`). */
function asksForPasswordForm(): boolean {
    return new URLSearchParams(window.location.search).get('login') === 'password';
}

// The sandbox is the primary call-to-action, so its two expected failures deserve to say what
// actually happened: 429 is the per-IP throttle (everyone behind one office/carrier gateway shares
// it), 503 is the unclaimed-account cap. Anything else stays generic.
function demoErrorKey(e: unknown): string {
    if (e instanceof ApiError && e.status === 429) return 'login.errors.demoRateLimited';
    if (e instanceof ApiError && e.status === 503) return 'login.errors.demoAtCapacity';
    return 'login.errors.demoFailed';
}

/**
 * `connecting`: signing in on the way to connecting an app (`/connect?next=…`). The hero says so and
 * carries the sign-in methods itself, with no dialog in between: signing in is the only thing to do
 * here. It doesn't sell the product beyond a line on what it is (someone coming from an assistant's
 * directory may not know), and the sandbox isn't offered: an unclaimed account can't connect.
 * Nor is the "session ended" note: whoever is here is on their way somewhere else.
 */
export function LoginPage({ next, connecting = false }: { next?: string; connecting?: boolean } = {}) {
    const { t } = useTranslation();
    const { setUser } = useAuth();
    const config = usePublicConfig();
    // A failed Telegram/Google redirect lands on "/" with the modal closed — auto-open it to show the error.
    const initialNoticeKey = readLoginNoticeKey();
    const initialNotice = initialNoticeKey ? t(initialNoticeKey) : null;
    const [modalOpen, setModalOpen] = useState(!connecting && (initialNotice != null || asksForPasswordForm()));
    const [error, setError] = useState<string | null>(initialNotice);
    const [busy, setBusy] = useState(false);
    // Someone was signed in here and didn't sign out: their session ended on its own (#363).
    const [lastSignIn, setLastSignIn] = useState(readLastSignIn);
    const [modalEmailFirst, setModalEmailFirst] = useState(false);
    const openModal = (emailFirst = false) => {
        setModalEmailFirst(emailFirst);
        setModalOpen(true);
    };
    const dismissSessionNote = () => {
        forgetSignIn();
        setLastSignIn(null);
    };
    // The menu marks the method they used, unless it can't sign them back in (a sandbox has none).
    const lastUsed = lastSignIn?.claimed ? lastSignIn.method : null;
    // Operator-listed password users are the only kind no sign-in can create.
    const canRegister = config.registrationOpen && (config.login.email || config.login.google || config.login.telegram);

    // Strip the notice from the URL so a refresh doesn't re-show it.
    useEffect(() => {
        if (initialNotice) window.history.replaceState(null, '', window.location.pathname);
    }, [initialNotice]);

    // Close the modal on Escape.
    useEffect(() => {
        if (!modalOpen) return;
        const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') setModalOpen(false); };
        window.addEventListener('keydown', onKey);
        return () => window.removeEventListener('keydown', onKey);
    }, [modalOpen]);

    const handleDemoLogin = async () => {
        setError(null);
        setBusy(true);
        try {
            const user = await demoLogin();
            setUser(user);
        } catch (e) {
            console.error('Start-now login failed', e);
            setError(t(demoErrorKey(e)));
        } finally {
            setBusy(false);
        }
    };

    const handleDevLogin = async () => {
        setError(null);
        setBusy(true);
        try {
            const user = await devLogin();
            setUser(user);
        } catch (e) {
            console.error('Dev login failed', e);
            setError(t('login.errors.devFailed'));
        } finally {
            setBusy(false);
        }
    };

    return (
        <div className={styles.page}>
            <header className={styles.nav}>
                <div className={styles.brand}>
                    <span className={styles.logoWrap}>
                        <span className="logo-tape">{config.branding.name}</span>
                        <span className={styles.beta}>beta</span>
                    </span>
                    <span className={styles.copyright}>© 2026</span>
                </div>
                {!connecting && (
                    <nav className={styles.navRight}>
                        <button type="button" className={styles.navLink} onClick={() => openModal()}>
                            {t('login.nav.logIn')}
                        </button>
                    </nav>
                )}
            </header>

            {lastSignIn && !connecting && (
                <SessionEndedNote
                    lastSignIn={lastSignIn}
                    config={config}
                    next={next}
                    onOpenMenu={openModal}
                    onDismiss={dismissSessionNote}
                />
            )}

            <main className={styles.stage}>
                <div className={styles.heroWrap}>
                    <div className={styles.heroSticky}>
                        <span className={styles.tape} style={{ top: -11, left: 70, transform: 'rotate(-7deg)' }} />
                        <span className={styles.tape} style={{ top: -11, right: 90, width: 90, transform: 'rotate(6deg)' }} />

                        {connecting ? (
                            <>
                                <div className={styles.heroTag}>{t('connectPage.tag')}</div>
                                <h1 className={`${styles.heroH1} ${styles.connectH1}`}>{t('connectPage.signIn.title', { appName: config.branding.name })}</h1>
                                <p className={styles.heroSub}>
                                    {t('connectPage.signIn.body', { appName: config.branding.name })}
                                    {' '}
                                    {t(canRegister ? 'connectPage.signIn.orRegister' : 'connectPage.signIn.existingOnly')}
                                </p>
                            </>
                        ) : (
                            <>
                                <div className={styles.heroTag}>{t('login.hero.tag')}</div>
                                <h1 className={styles.heroH1}>
                                    {t('login.hero.titleLine1')}<br />
                                    <em className={styles.heroEm}>{t('login.hero.titleLine2')}</em>
                                </h1>
                                <p className={styles.heroSub}>
                                    {t('login.hero.sub')}
                                </p>
                            </>
                        )}

                        {/* The sandbox leads: nobody signs in to a product they haven't seen, and an
                            unclaimed account becomes a full one just by linking email or Telegram.
                            An instance without the sandbox leads with sign-in instead. */}
                        {connecting ? (
                            <div className={styles.connectMethods}>
                                <SignInMethods
                                    config={config}
                                    busy={busy}
                                    next={next}
                                    lastUsed={lastUsed}
                                    onDevLogin={handleDevLogin}
                                />
                            </div>
                        ) : (
                            <div className={styles.ctaRow}>
                                {config.login.demo ? (
                                    <>
                                        <button
                                            type="button"
                                            className={styles.getStarted}
                                            onClick={handleDemoLogin}
                                            disabled={busy}
                                        >
                                            {t('login.hero.startNow')} <Arrow direction="forward" />
                                        </button>
                                        <button
                                            type="button"
                                            className={styles.sandboxLink}
                                            onClick={() => openModal()}
                                            disabled={busy}
                                        >
                                            {t('login.hero.signIn')}
                                        </button>
                                    </>
                                ) : (
                                    <button
                                        type="button"
                                        className={styles.getStarted}
                                        onClick={() => openModal()}
                                        disabled={busy}
                                    >
                                        {t('login.hero.signInPrimary')} <Arrow direction="forward" />
                                    </button>
                                )}
                            </div>
                        )}
                        {/* "Start now" can fail with the modal closed; the modal shows its own copy. */}
                        {error && !modalOpen && <p className={`${styles.error} ${styles.heroError}`} role="alert">{error}</p>}
                    </div>
                </div>

                {!connecting && <div className={styles.satGrid}>
                    <div className={`${styles.sat} ${styles.satPink}`}>
                        <div className={styles.satTag}>{t('login.satellites.problemTag')}</div>
                        <h2 className={styles.satH}>{t('login.satellites.problemTitle')}</h2>
                    </div>

                    <div className={`${styles.sat} ${styles.satPeach}`}>
                        <span className={styles.tape} style={{ top: -9, left: 26, transform: 'rotate(-4deg)' }} />
                        <div className={styles.satTag}>{t('login.satellites.payoffTag')}</div>
                        <h2 className={styles.satH}>{t('login.satellites.payoffTitle')}</h2>
                        <div className={styles.satMeta}>{t('login.satellites.payoffMeta')}</div>
                    </div>

                    <div className={`${styles.sat} ${styles.satBlue}`}>
                        <div className={styles.satTag}>{t('login.satellites.methodTag')}</div>
                        <h2 className={styles.satH}>{t('login.satellites.methodTitle')}</h2>
                        <div className={styles.satMeta}>{t('login.satellites.methodMeta')}</div>
                    </div>

                    <div className={`${styles.sat} ${styles.satMint}`}>
                        <span className={styles.tape} style={{ top: -9, right: 30, transform: 'rotate(5deg)' }} />
                        <div className={styles.satTag}>{t('login.satellites.privacyTag')}</div>
                        <h2 className={styles.satH}>{t(config.aiZeroDataRetention ? 'login.satellites.privacyTitle' : 'login.satellites.privacyTitleNoZdr')}</h2>
                    </div>
                </div>}
            </main>

            {/* Confirmed LCP element on this page (measured via PerformanceObserver) — srcset trims
                bytes on mobile, and fetchPriority="high" tells the browser not to defer the one
                image the LCP metric is actually waiting on. */}
            <img
                className="pineapple-pet"
                src={pineappleUrl}
                srcSet={`${pineappleSmUrl} 280w, ${pineappleUrl} 345w`}
                sizes={PINEAPPLE_SIZES}
                alt=""
                aria-hidden="true"
                decoding="async"
                fetchPriority="high"
            />

            {modalOpen && (
                <LoginModal
                    config={config}
                    busy={busy}
                    error={error}
                    next={next}
                    lastUsed={lastUsed}
                    initialEmailMode={modalEmailFirst}
                    onDevLogin={handleDevLogin}
                    onClose={() => setModalOpen(false)}
                />
            )}
        </div>
    );
}

/**
 * Shown instead of nothing when the visitor was signed in here and didn't sign out (#363), so a
 * returning user isn't greeted like a stranger. A saved account gets a one-click way back in with
 * the method it used last; a sandbox has none, so it's told so and pointed at a fresh one.
 */
function SessionEndedNote({
    lastSignIn,
    config,
    next,
    onOpenMenu,
    onDismiss,
}: {
    lastSignIn: LastSignIn;
    config: PublicConfig;
    next?: string;
    onOpenMenu: (emailFirst?: boolean) => void;
    onDismiss: () => void;
}) {
    const { t } = useTranslation();
    const { method, claimed } = lastSignIn;

    let action: ReactNode = null;
    if (claimed) {
        const label = t('login.sessionEnded.signInAgain');
        if (method === 'google' && config.login.google) {
            action = <a href={googleLoginUrl(next)} className={`${styles.channelBtn} ${styles.sessionNoteAction}`}><GoogleIcon /> {label}</a>;
        } else if (method === 'telegram' && config.login.telegram) {
            action = <a href={telegramLoginUrl(next)} className={`${styles.channelBtn} ${styles.sessionNoteAction}`}><TelegramIcon /> {label}</a>;
        } else {
            // Email needs an address and a password needs typing, so both go through the menu;
            // so does a method this instance no longer offers, or none remembered.
            const emailFirst = method === 'email' && config.login.email;
            action = (
                <button type="button" className={`${styles.channelBtn} ${styles.sessionNoteAction}`} onClick={() => onOpenMenu(emailFirst)}>
                    {emailFirst && <MailIcon />} {label}
                </button>
            );
        }
    }

    return (
        <div className={styles.sessionNote} role="status">
            <p className={styles.sessionNoteText}>
                {t(claimed ? 'login.sessionEnded.message' : 'login.sessionEnded.sandboxMessage')}
            </p>
            {action}
            <button type="button" className={styles.sessionNoteDismiss} onClick={onDismiss} aria-label={t('login.sessionEnded.dismiss')}>✕</button>
        </div>
    );
}

function LastUsedBadge() {
    const { t } = useTranslation();
    return <span className={styles.lastUsed}>{t('login.modal.lastUsed')}</span>;
}

function LoginModal({
    config,
    busy,
    error,
    next,
    lastUsed,
    initialEmailMode,
    onDevLogin,
    onClose,
}: {
    config: PublicConfig;
    busy: boolean;
    error: string | null;
    next?: string;
    lastUsed: LoginMethod | null;
    initialEmailMode: boolean;
    onDevLogin: () => void;
    onClose: () => void;
}) {
    const { t } = useTranslation();
    // Keyboard and screen-reader users need focus to land in the dialog, stay there while it's
    // open (the page behind it is still in the DOM), and return to whatever opened it on close.
    const dialogRef = useRef<HTMLDivElement>(null);
    // Captured during the first render: by the time an effect runs, autoFocus has already moved focus.
    const [opener] = useState(() => (document.activeElement instanceof HTMLElement ? document.activeElement : null));
    useEffect(() => {
        const dialog = dialogRef.current;
        if (dialog && !dialog.contains(document.activeElement)) {
            (dialog.querySelector<HTMLElement>('input') ?? dialog).focus();
        }
        return () => opener?.focus();
    }, [opener]);

    const trapTab = (e: ReactKeyboardEvent<HTMLDivElement>) => {
        if (e.key !== 'Tab' || !dialogRef.current) return;
        const focusables = dialogRef.current.querySelectorAll<HTMLElement>(
            'a[href], button:not(:disabled), input:not(:disabled), select:not(:disabled), textarea:not(:disabled)',
        );
        if (focusables.length === 0) return;
        const first = focusables[0];
        const last = focusables[focusables.length - 1];
        const active = document.activeElement;
        if (e.shiftKey && (active === first || active === dialogRef.current)) {
            e.preventDefault();
            last.focus();
        } else if (!e.shiftKey && active === last) {
            e.preventDefault();
            first.focus();
        }
    };

    return (
        <ModalBackdrop className={styles.overlay} onDismiss={onClose}>
            <div
                ref={dialogRef}
                className={styles.modal}
                onKeyDown={trapTab}
                role="dialog"
                aria-modal="true"
                aria-labelledby="login-modal-title"
                tabIndex={-1}
            >
                <button type="button" className={styles.modalClose} onClick={onClose} aria-label={t('login.modal.close')}>✕</button>

                <div className={styles.modalTag}>{t('login.modal.tag')}</div>
                <h2 id="login-modal-title" className={styles.modalH}>{t('login.modal.title')}</h2>
                {!config.registrationOpen && <p className={styles.modalSub}>{t('login.modal.subClosed')}</p>}

                <SignInMethods
                    config={config}
                    busy={busy}
                    next={next}
                    lastUsed={lastUsed}
                    initialEmailMode={initialEmailMode}
                    onDevLogin={onDevLogin}
                />

                {error && <p className={styles.error} role="alert">{error}</p>}
            </div>
        </ModalBackdrop>
    );
}

/** The sign-in methods this instance offers, with the fine print: in the dialog, or on the connect page itself. */
function SignInMethods({
    config,
    busy,
    next,
    lastUsed,
    initialEmailMode = false,
    onDevLogin,
}: {
    config: PublicConfig;
    busy: boolean;
    next?: string;
    lastUsed: LoginMethod | null;
    initialEmailMode?: boolean;
    onDevLogin: () => void;
}) {
    const { t } = useTranslation();
    const [emailMode, setEmailMode] = useState(initialEmailMode);
    const [email, setEmail] = useState('');
    const [emailSent, setEmailSent] = useState(false);
    const [emailBusy, setEmailBusy] = useState(false);
    const [emailErr, setEmailErr] = useState<string | null>(null);

    const submitEmail = async (e: FormEvent) => {
        e.preventDefault();
        const trimmed = email.trim();
        if (!trimmed) return;
        setEmailBusy(true);
        setEmailErr(null);
        try {
            await requestEmailLogin(trimmed, next);
            setEmailSent(true);
        } catch (err) {
            console.error('Email login request failed', err);
            // A blocked (disposable) domain is the one failure the user can act on, so name it.
            const blocked = err instanceof ApiError && err.code === 'BLOCKED_EMAIL_DOMAIN';
            setEmailErr(t(blocked ? 'login.errors.blockedEmailDomain' : 'login.errors.emailSendFailed'));
        } finally {
            setEmailBusy(false);
        }
    };

    return (
        <>
            <div className={styles.channels}>
                {(config.login.password || asksForPasswordForm()) && <PasswordForm />}

                {config.login.google && (
                    <a
                        href={googleLoginUrl(next)}
                        className={styles.channelBtn}
                    >
                        <GoogleIcon /> {t('login.modal.google')}
                        {lastUsed === 'google' && <LastUsedBadge />}
                    </a>
                )}

                {config.login.telegram && (
                    <a
                        href={telegramLoginUrl(next)}
                        className={styles.channelBtn}
                    >
                        <TelegramIcon /> {t('login.modal.telegram')}
                        {lastUsed === 'telegram' && <LastUsedBadge />}
                    </a>
                )}

                {!config.login.email ? null : emailSent ? (
                    <p className={styles.emailSent} role="status">
                        <Trans
                            i18nKey="login.modal.emailSent"
                            values={{ email: email.trim() }}
                            components={{ strong: <strong /> }}
                        />
                    </p>
                ) : emailMode ? (
                    <form className={styles.emailForm} onSubmit={submitEmail}>
                        <input
                            type="email"
                            className={styles.emailInput}
                            placeholder={t('login.modal.emailPlaceholder')}
                            aria-label={t('login.modal.emailLabel')}
                            autoComplete="email"
                            value={email}
                            onChange={(e) => setEmail(e.target.value)}
                            autoFocus
                            required
                        />
                        <button
                            type="submit"
                            className={`${styles.channelBtn} ${styles.channelSubmit}`}
                            disabled={emailBusy}
                        >
                            {emailBusy ? t('login.modal.sending') : t('login.modal.sendLink')}
                        </button>
                        {emailErr && <p className={styles.error} role="alert">{emailErr}</p>}
                    </form>
                ) : (
                    <button
                        type="button"
                        className={styles.channelBtn}
                        onClick={() => setEmailMode(true)}
                    >
                        <MailIcon /> {t('login.modal.continueEmail')}
                        {lastUsed === 'email' && <LastUsedBadge />}
                    </button>
                )}
            </div>

            {!config.login.password && !config.login.telegram && !config.login.google && !config.login.email && (
                <p className={styles.error}>{t('login.modal.noMethods')}</p>
            )}

            {/* <p className={styles.moreNote}>{t('login.modal.moreWays')}</p> */}

            {/* Agreeing to terms that aren't published makes no sense: an instance without either page has no fine print. */}
            {config.contentPages.includes('terms') && config.contentPages.includes('privacy') && (
                <p className={styles.fine}>
                    <Trans
                        i18nKey="login.modal.fine"
                        components={{ terms: <Link to="/terms" />, privacy: <Link to="/privacy" /> }}
                    />
                </p>
            )}

            {import.meta.env.DEV && (
                <button type="button" className={styles.devBtn} onClick={onDevLogin} disabled={busy}>
                    {t('login.modal.devLogin')}
                </button>
            )}
        </>
    );
}

// Operator-listed users (TASKER_LOCAL_USERS). The autocomplete attributes let password managers
// offer to save and fill the credentials.
function PasswordForm() {
    const { t } = useTranslation();
    const { setUser } = useAuth();
    const [username, setUsername] = useState('');
    const [password, setPassword] = useState('');
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState<string | null>(null);

    const submit = async (e: FormEvent) => {
        e.preventDefault();
        setBusy(true);
        setError(null);
        try {
            setUser(await passwordLogin(username.trim(), password));
        } catch (err) {
            console.error('Password login failed', err);
            if (err instanceof ApiError && err.code === 'INVALID_CREDENTIALS') setError(t('login.errors.invalidCredentials'));
            else if (err instanceof ApiError && err.status === 429) setError(t('login.errors.passwordRateLimited'));
            else setError(t('login.errors.passwordFailed'));
            setBusy(false);
        }
    };

    return (
        <form className={styles.emailForm} onSubmit={submit}>
            <input
                type="text"
                name="username"
                className={styles.emailInput}
                placeholder={t('login.modal.username')}
                aria-label={t('login.modal.username')}
                autoComplete="username"
                autoCapitalize="none"
                spellCheck={false}
                value={username}
                onChange={(e) => setUsername(e.target.value)}
                autoFocus
                required
            />
            <input
                type="password"
                name="password"
                className={styles.emailInput}
                placeholder={t('login.modal.password')}
                aria-label={t('login.modal.password')}
                autoComplete="current-password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                required
            />
            <button type="submit" className={`${styles.channelBtn} ${styles.channelSubmit}`} disabled={busy}>
                {busy ? t('login.modal.signingIn') : t('login.modal.passwordSubmit')}
            </button>
            {error && <p className={styles.error} role="alert">{error}</p>}
        </form>
    );
}
