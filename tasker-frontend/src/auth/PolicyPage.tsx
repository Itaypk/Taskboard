import { useEffect, useState, type MouseEvent } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { fetchContentPage, markWhatsNewSeen } from '../api';
import { useAuth } from './AuthContext';
import { usePublicConfig, type ContentPageSlug } from '../publicConfig';
import { prerenderedBody } from '../prerendered';
import { Arrow } from '../components/Arrow';
import styles from './PolicyPage.module.css';

/**
 * Page bodies already shown in this tab. The text only changes with a release, so going back to a page
 * shows it straight away instead of a blank page while it revalidates.
 */
const loaded = new Map<ContentPageSlug, string>();

/** Root-relative hrefs (`/privacy`) are our own routes; the server opens every other link in a new tab. */
function isInternalHref(href: string | null): href is string {
    return href !== null && href.startsWith('/') && !href.startsWith('//');
}

/**
 * The page text: from the document on a direct load (the server rendered it there), otherwise from the
 * server's content API. Either way it's the server's one rendering of the markdown (`ContentPageRenderer`),
 * so the SPA carries no copy of the text or a markdown library for it.
 */
function usePageBody(slug: ContentPageSlug): { html: string | null; failed: boolean } {
    const [html, setHtml] = useState<string | null>(() => loaded.get(slug) ?? prerenderedBody(`/${slug}`));
    const [failed, setFailed] = useState(false);

    useEffect(() => {
        if (html !== null) return;
        let cancelled = false;
        fetchContentPage(slug)
            .then(page => {
                // "What's new" is refetched each time: a tab left open across a release would show the old one.
                if (slug !== 'whats-new') loaded.set(slug, page.html);
                if (!cancelled) setHtml(page.html);
            })
            .catch(() => {
                if (!cancelled) setFailed(true);
            });
        return () => { cancelled = true; };
    }, [slug, html]);

    return { html, failed };
}

interface PolicyPageProps {
    title: string;
    slug: ContentPageSlug;
}

function PolicyPage({ title, slug }: PolicyPageProps) {
    const { t, i18n } = useTranslation();
    const navigate = useNavigate();
    const { branding } = usePublicConfig();
    const { html, failed } = usePageBody(slug);
    // `document.title` is owned by `useDocumentTitle` in `App`. The page text stays English
    // (docs/archive/I18N.md), so say so to anyone reading the page in another language, and mark the
    // text as English so screen readers don't read it with the UI language's voice and an RTL UI
    // doesn't mirror it.
    // Compared on the base language: British English (`en-GB`) is English too.
    const englishOnly = i18n.resolvedLanguage?.split('-')[0] !== 'en';

    // Route in-app links through the router; a plain <a> would reload the whole app.
    const handleClick = (e: MouseEvent) => {
        const href = (e.target as HTMLElement).closest('a')?.getAttribute('href') ?? null;
        if (!isInternalHref(href) || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey || e.button !== 0) return;
        e.preventDefault();
        navigate(href);
    };

    return (
        <main className="board-wrap">
            {/* Same markup and global classes as the server's rendering in index.html. */}
            <article className="content-page">
                <header>
                    <h1>{title}</h1>
                    <Link to="/" className="link-btn"><Arrow direction="back" /> {t('policyPage.backHome', { appName: branding.name })}</Link>
                </header>
                {englishOnly && <p className={styles.notice}>{t('policyPage.englishOnly')}</p>}
                {failed && <p role="alert">{t('policyPage.loadFailed')}</p>}
                <div
                    lang="en"
                    dir="ltr"
                    className="markdown-content"
                    aria-busy={html === null && !failed}
                    onClick={handleClick}
                    // The server's rendering of our own markdown, with raw HTML escaped (ContentPageRenderer).
                    dangerouslySetInnerHTML={{ __html: html ?? '' }}
                />
            </article>
        </main>
    );
}

export function TermsPage() {
    const { t } = useTranslation();
    return <PolicyPage title={t('policyPage.termsTitle')} slug="terms" />;
}

export function PrivacyPage() {
    const { t } = useTranslation();
    return <PolicyPage title={t('policyPage.privacyTitle')} slug="privacy" />;
}

export function AboutPage() {
    const { t } = useTranslation();
    return <PolicyPage title={t('policyPage.aboutTitle')} slug="about" />;
}

export function FaqPage() {
    const { t } = useTranslation();
    return <PolicyPage title={t('policyPage.faqTitle')} slug="faq" />;
}

export function AssistantsPage() {
    const { t } = useTranslation();
    return <PolicyPage title={t('policyPage.assistantsTitle')} slug="assistants" />;
}

export function WhatsNewPage() {
    const { t } = useTranslation();
    const { state } = useAuth();
    const signedIn = state.status === 'authenticated';

    useEffect(() => {
        if (signedIn) markWhatsNewSeen().catch(() => { /* the menu keeps its dot */ });
    }, [signedIn]);

    return <PolicyPage title={t('policyPage.whatsNewTitle')} slug="whats-new" />;
}
