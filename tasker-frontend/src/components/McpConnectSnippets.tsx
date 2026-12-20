import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useBranding } from '../publicConfig';
import styles from './ApiTokens.module.css';
import { mcpServerKey } from './mcpServerKey';

/**
 * Ready-to-paste MCP client configs for a freshly created token. Shown only next to the one-time
 * secret, because that is the only moment the full token is known: afterwards the user would have to
 * edit the placeholder in by hand. The URL is this page's origin, since the SPA is served same-origin
 * from the instance's base URL.
 */
export function McpConnectSnippets({ token }: { token: string }) {
    const { t } = useTranslation();
    const { name: appName } = useBranding();
    const url = `${window.location.origin}/mcp`;
    const key = mcpServerKey(appName);

    const claudeCode = `claude mcp add --transport http ${key} ${url} --header "Authorization: Bearer ${token}"`;
    const json = JSON.stringify(
        { mcpServers: { [key]: { url, headers: { Authorization: `Bearer ${token}` } } } },
        null,
        2,
    );

    return (
        <details className={styles.mcp}>
            <summary>{t('apiTokens.mcp.summary')}</summary>
            <p className={styles.mcpHint}>{t('apiTokens.mcp.hint')}</p>
            <Snippet label={t('apiTokens.mcp.claudeCode')} text={claudeCode} />
            <Snippet label={t('apiTokens.mcp.json')} text={json} />
        </details>
    );
}

function Snippet({ label, text }: { label: string; text: string }) {
    const { t } = useTranslation();
    const [copied, setCopied] = useState(false);

    const handleCopy = async () => {
        try {
            await navigator.clipboard.writeText(text);
            setCopied(true);
        } catch {
            // Clipboard access can be denied; the snippet is selectable on screen either way.
            setCopied(false);
        }
    };

    return (
        <div className={styles.snippet}>
            <div className={styles.snippetHeader}>
                <span>{label}</span>
                <button type="button" className="btn btn--ghost" onClick={handleCopy}>
                    {copied ? t('apiTokens.copied') : t('apiTokens.copy')}
                </button>
            </div>
            <pre className={`${styles.secret} ${styles.snippetText}`}>{text}</pre>
        </div>
    );
}
