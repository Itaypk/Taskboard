import type { OAuthScope } from '../api';

// Helpers for ConnectPage, apart so that file exports only components (fast refresh).

/** Where the server's authorization endpoint lives; `next` may only point there. */
const AUTHORIZE_PATH = '/oauth2/authorize';
export const SCOPES: OAuthScope[] = ['read', 'write', 'plan'];

/** The authorization URL to return to after signing in, or null when `next` is anything else. */
export function authorizationNext(next: string | null): string | null {
    return next && next.startsWith(`${AUTHORIZE_PATH}?`) && !next.includes('\\') ? next : null;
}

/** Full page loads, out of the SPA: to the server's authorization endpoint, then to the app. Swappable in tests. */
export const leavePage = {
    replace: (url: string) => window.location.replace(url),
    assign: (url: string) => window.location.assign(url),
};
