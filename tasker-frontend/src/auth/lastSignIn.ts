import type { AuthUser, LoginMethod } from './authApi';

/**
 * A note, kept in this browser, that someone was signed in here and how. It is what lets the
 * landing page tell a returning user whose session ended on its own (expiry, revocation from
 * another device, a server-side problem) from a first-time visitor: the server can't, since an
 * expired cookie is simply no longer sent. A deliberate sign-out forgets it.
 *
 * Only the method and whether the account was saved, never a name or an address: computers get
 * shared, and the next person at this one sees the note.
 */
export interface LastSignIn {
    /** Null when the session predates the server reporting it; "Sign in again" then opens the menu. */
    method: LoginMethod | null;
    /** False for a sandbox (unclaimed) account, which has no way back in once its session ends. */
    claimed: boolean;
}

const STORAGE_KEY = 'backlog.lastSignIn';

const METHODS: readonly LoginMethod[] = ['telegram', 'google', 'email', 'password', 'demo', 'dev'];

export function readLastSignIn(): LastSignIn | null {
    try {
        const raw = localStorage.getItem(STORAGE_KEY);
        if (!raw) return null;
        const parsed: unknown = JSON.parse(raw);
        if (typeof parsed !== 'object' || parsed === null) return null;
        const { method, claimed } = parsed as Record<string, unknown>;
        return {
            method: METHODS.includes(method as LoginMethod) ? (method as LoginMethod) : null,
            claimed: claimed === true,
        };
    } catch {
        return null;
    }
}

export function rememberSignIn(user: AuthUser): void {
    // A session from before the server reported its method keeps whatever was remembered earlier.
    const method = user.loginMethod ?? readLastSignIn()?.method ?? null;
    try {
        localStorage.setItem(STORAGE_KEY, JSON.stringify({ method, claimed: user.claimed }));
    } catch {
        // Storage unavailable: an ended session just shows the plain landing page, as before.
    }
}

export function forgetSignIn(): void {
    try {
        localStorage.removeItem(STORAGE_KEY);
    } catch {
        // Nothing stored, then.
    }
}
