/**
 * Instance settings the SPA needs before (and after) sign-in: which login methods to offer and what
 * the instance calls itself. The server inlines them into `index.html` as
 * `<script id="app-config" type="application/json">` (`IndexHtmlController`), so they're read
 * synchronously at boot — no request on the critical path, and nothing changes after first paint.
 * The same object is also served at `GET /api/public/config` for scripts.
 *
 * Falls back to the hosted instance's values when the block is missing or unparseable: the Vite dev
 * server and unit tests have no server to fill it in.
 */
export interface PublicConfig {
    login: {
        telegram: boolean;
        google: boolean;
        email: boolean;
        password: boolean;
        demo: boolean;
    };
    /** False when only existing accounts and operator-listed users can sign in. */
    registrationOpen: boolean;
    /** What the instance calls itself, and where users can reach whoever runs it. */
    branding: {
        name: string;
        supportEmail: string;
        abuseEmail: string;
    };
    /** The instance has an AI provider configured; without one, planning and other AI features are hidden. */
    ai: boolean;
    /** AI is on and every AI call goes only to zero-data-retention endpoints (`TASKER_AI_OPENROUTER_ZERO_DATA_RETENTION`; never for an OpenAI-compatible provider). */
    aiZeroDataRetention: boolean;
    /** Users can get a personal inbound email address that turns mail into tasks (`TASKER_INBOUND_MAIL_*`). */
    inboundMail: boolean;
    /** Users can connect their own calendars (secret iCal addresses) for the planner to read; needs AI. */
    calendarSources: boolean;
    /** Users can add public holiday calendars for the planner (`TASKER_HOLIDAY_CALENDARS_ENABLED`); needs AI. */
    holidayCalendars: boolean;
    /** The content pages this instance serves (`TASKER_HIDDEN_PAGES` turns pages off); a hidden one is a 404. */
    contentPages: ContentPageSlug[];
    /**
     * What the instance can send users. Settings hides a channel the instance lacks (the user can't
     * fix that), and keeps "connect / verify" hints for what the user can.
     */
    delivery: {
        /** A Telegram bot runs: reminders and digests can go out on Telegram. */
        telegramBot: boolean;
        /** Email is configured: verification links, calendar invitations, email digests. */
        email: boolean;
        /** The instance isn't on a loopback address, so calendar services can poll a subscription. */
        calendarFeed: boolean;
    };
    /** MCP clients can connect by signing in (`tasker.mcp.oauth.enabled`), so Settings lists them. */
    connectedApps: boolean;
}

export type ContentPageSlug = 'terms' | 'privacy' | 'about' | 'faq' | 'assistants' | 'whats-new';

/** Whether this instance serves the content page at `slug`. */
export function isContentPageShown(slug: ContentPageSlug): boolean {
    return getPublicConfig().contentPages.includes(slug);
}

export const DEFAULT_PUBLIC_CONFIG: PublicConfig = {
    login: { telegram: true, google: true, email: true, password: false, demo: true },
    registrationOpen: true,
    branding: {
        name: 'Backlog.fyi',
        supportEmail: 'hello@backlog.fyi',
        abuseEmail: 'abuse@backlog.fyi',
    },
    ai: true,
    aiZeroDataRetention: true,
    inboundMail: false,
    calendarSources: true,
    holidayCalendars: true,
    contentPages: ['terms', 'privacy', 'about', 'faq', 'assistants', 'whats-new'],
    delivery: { telegramBot: true, email: true, calendarFeed: true },
    connectedApps: false,
};

let cached: PublicConfig | null = null;

function readInlineConfig(): PublicConfig {
    const text = document.getElementById('app-config')?.textContent;
    if (!text) return DEFAULT_PUBLIC_CONFIG;
    try {
        const parsed = JSON.parse(text) as Partial<PublicConfig> | null;
        // A field the server didn't send (an older backend) keeps its default rather than reading as undefined.
        return { ...DEFAULT_PUBLIC_CONFIG, ...parsed };
    } catch (e) {
        console.error('Unreadable instance config in index.html; showing defaults', e);
        return DEFAULT_PUBLIC_CONFIG;
    }
}

export function getPublicConfig(): PublicConfig {
    cached ??= readInlineConfig();
    return cached;
}

/**
 * Hook form of [getPublicConfig]. The value is fixed for the page's lifetime, so this never
 * re-renders anything; it exists so components read config the same way they read other context.
 */
export function usePublicConfig(): PublicConfig {
    return getPublicConfig();
}

/** The instance's name and contact addresses. */
export function useBranding(): PublicConfig['branding'] {
    return getPublicConfig().branding;
}

/** Tests only: forget the parsed config so the next read sees the current DOM. */
export function resetPublicConfigForTests(): void {
    cached = null;
}
