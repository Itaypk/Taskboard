import { afterEach, describe, expect, it } from 'vitest';
import type { AuthUser } from './authApi';
import { forgetSignIn, readLastSignIn, rememberSignIn } from './lastSignIn';

const user = (overrides: Partial<AuthUser> = {}): AuthUser => ({
    id: 'u1',
    telegramId: null,
    telegramUsername: null,
    telegramFirstName: null,
    telegramPhotoUrl: null,
    telegramChatReady: false,
    email: 'someone@example.com',
    claimed: true,
    preferredLanguage: 'en-US',
    loginMethod: 'google',
    ...overrides,
});

afterEach(() => localStorage.clear());

describe('lastSignIn', () => {
    it('remembers the method and whether the account is saved, and nothing personal', () => {
        rememberSignIn(user());
        expect(readLastSignIn()).toEqual({ method: 'google', claimed: true });
        expect(localStorage.getItem('backlog.lastSignIn')).not.toContain('example.com');
    });

    it('keeps the remembered method when an older session reports none', () => {
        rememberSignIn(user({ loginMethod: 'telegram' }));
        rememberSignIn(user({ loginMethod: null }));
        expect(readLastSignIn()?.method).toBe('telegram');
    });

    it('reads nothing after a deliberate sign-out', () => {
        rememberSignIn(user());
        forgetSignIn();
        expect(readLastSignIn()).toBeNull();
    });

    it('ignores what it does not recognize', () => {
        localStorage.setItem('backlog.lastSignIn', '{"method":"carrier-pigeon","claimed":true}');
        expect(readLastSignIn()).toEqual({ method: null, claimed: true });
        localStorage.setItem('backlog.lastSignIn', 'not json');
        expect(readLastSignIn()).toBeNull();
    });
});
