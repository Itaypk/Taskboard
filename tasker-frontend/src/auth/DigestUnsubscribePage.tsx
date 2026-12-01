import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { ApiError } from '../api';
import { unsubscribeDailyDigest } from './authApi';
import layout from './LoginPage.module.css';
import styles from './EmailLoginConfirmPage.module.css';
import { Arrow } from '../components/Arrow';
import { useBranding } from '../publicConfig';

type PageState =
    | { phase: 'ready' }
    | { phase: 'working' }
    | { phase: 'success' }
    | { phase: 'error'; message: string };

/**
 * Where an emailed daily digest's "Unsubscribe" link lands. Opening the page changes nothing (mail
 * scanners open links ahead of the reader); only the button turns the digest off.
 */
export function DigestUnsubscribePage() {
    const { t } = useTranslation();
    const { name: appName } = useBranding();
    const token = new URLSearchParams(window.location.search).get('token');

    const [state, setState] = useState<PageState>(
        token ? { phase: 'ready' } : { phase: 'error', message: t('digestUnsubscribe.errors.expired') },
    );

    const handleUnsubscribe = async () => {
        if (!token) return;
        setState({ phase: 'working' });
        try {
            await unsubscribeDailyDigest(token);
            setState({ phase: 'success' });
        } catch (err) {
            const expired = err instanceof ApiError && err.status === 404;
            setState({ phase: 'error', message: t(expired ? 'digestUnsubscribe.errors.expired' : 'digestUnsubscribe.errors.generic') });
        }
    };

    return (
        <div className={layout.page}>
            <header className={layout.nav}>
                <div className={layout.brand}>
                    <span className={layout.logoWrap}>
                        <span className="logo-tape">{appName}</span>
                        <span className={layout.beta}>beta</span>
                    </span>
                    <span className={layout.copyright}>© 2026</span>
                </div>
            </header>

            <div className={layout.stage}>
                <div className={styles.card} aria-live="polite">
                    <div className={styles.cardTag}>{t('digestUnsubscribe.tag')}</div>
                    {state.phase === 'success' ? (
                        <>
                            <h1 className={styles.cardH}>{t('digestUnsubscribe.successTitle')}</h1>
                            <p className={styles.cardBody}>{t('digestUnsubscribe.successBody')}</p>
                        </>
                    ) : (
                        <>
                            <h1 className={styles.cardH}>{t('digestUnsubscribe.title')}</h1>
                            <p className={styles.cardBody}>{t('digestUnsubscribe.body')}</p>
                            <button
                                type="button"
                                className={styles.actionBtn}
                                onClick={handleUnsubscribe}
                                disabled={state.phase === 'working' || state.phase === 'error'}
                            >
                                {state.phase === 'working' ? (
                                    <span className={styles.spinner} aria-label={t('digestUnsubscribe.working')} />
                                ) : (
                                    t('digestUnsubscribe.button')
                                )}
                            </button>
                            {state.phase === 'error' && (
                                <p className={styles.errorMsg} role="alert">{state.message}</p>
                            )}
                        </>
                    )}
                    <Link to="/" className={styles.backLink}>
                        <Arrow direction="back" /> {t('digestUnsubscribe.backToApp')}
                    </Link>
                </div>
            </div>
        </div>
    );
}
