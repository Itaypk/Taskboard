import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PublicConfig } from '../publicConfig';

const { demoLogin, passwordLogin, setUser } = vi.hoisted(() => ({
    demoLogin: vi.fn(),
    passwordLogin: vi.fn(),
    setUser: vi.fn(),
}));

vi.mock('./authApi', async () => {
    const actual = await vi.importActual<typeof import('./authApi')>('./authApi');
    return { ...actual, demoLogin, passwordLogin };
});

vi.mock('./AuthContext', () => ({
    useAuth: () => ({ state: { status: 'unauthenticated' }, setUser, refresh: vi.fn() }),
}));

import { ApiError } from '../api';
import { resetPublicConfigForTests } from '../publicConfig';
import { LoginPage } from './LoginPage';

const selfHosted: PublicConfig = {
    login: { telegram: false, google: false, email: false, password: true, demo: false },
    registrationOpen: false,
    branding: { name: 'Acme Tasks', supportEmail: 'help@acme.test', abuseEmail: 'abuse@acme.test' },
    ai: false,
    aiZeroDataRetention: false,
    inboundMail: false,
    calendarSources: false,
    holidayCalendars: false,
    contentPages: ['terms', 'privacy', 'about', 'faq'],
    delivery: { telegramBot: false, email: false, calendarFeed: false },
    connectedApps: false,
};

/** What IndexHtmlController inlines into the served page. */
function withInlineConfig(config: PublicConfig | string) {
    const script = document.createElement('script');
    script.id = 'app-config';
    script.type = 'application/json';
    script.textContent = typeof config === 'string' ? config : JSON.stringify(config);
    document.head.appendChild(script);
}

function renderPage() {
    render(
        <MemoryRouter>
            <LoginPage />
        </MemoryRouter>,
    );
}

beforeEach(() => {
    vi.clearAllMocks();
    resetPublicConfigForTests();
    window.history.replaceState(null, '', '/');
});
afterEach(() => {
    cleanup();
    localStorage.clear();
    document.getElementById('app-config')?.remove();
    vi.restoreAllMocks();
});

describe('LoginPage', () => {
    it('drops the fine print when the instance publishes no terms or privacy policy', async () => {
        withInlineConfig({ ...selfHosted, contentPages: ['terms', 'about'] });
        renderPage();
        fireEvent.click(await screen.findByRole('button', { name: /^Sign in/ }));

        expect(screen.getByLabelText('Username')).toBeInTheDocument();
        expect(screen.queryByText(/you agree to our/)).not.toBeInTheDocument();
    });

    it('shows only the methods the instance offers', async () => {
        withInlineConfig(selfHosted);
        renderPage();

        // Without the sandbox, sign-in becomes the primary call-to-action.
        const signIn = await screen.findByRole('button', { name: /^Sign in/ });
        expect(screen.queryByRole('button', { name: /no sign-up/ })).not.toBeInTheDocument();

        fireEvent.click(signIn);

        expect(screen.getByLabelText('Username')).toBeInTheDocument();
        expect(screen.getByLabelText('Password')).toBeInTheDocument();
        expect(screen.queryByRole('link', { name: /Telegram/ })).not.toBeInTheDocument();
        expect(screen.queryByRole('link', { name: /Google/ })).not.toBeInTheDocument();
        expect(screen.queryByRole('button', { name: /Continue with email/ })).not.toBeInTheDocument();
        expect(screen.getByText('Sign in with an existing account.')).toBeInTheDocument();
        expect(screen.getByRole('link', { name: 'Privacy Policy' })).toHaveAttribute('href', '/privacy');
    });

    it('offers Google sign-in when configured, carrying the registration hints', async () => {
        withInlineConfig({ ...selfHosted, login: { ...selfHosted.login, google: true } });
        renderPage();

        fireEvent.click(await screen.findByRole('button', { name: /^Sign in/ }));

        const google = screen.getByRole('link', { name: 'Continue with Google' });
        expect(google.getAttribute('href')).toMatch(/^\/api\/auth\/google\/start\?.*lang=en/);
    });

    it('opens with the notice when Google sign-in hit an existing email', () => {
        window.history.replaceState(null, '', '/?googleLogin=emailConflict');
        withInlineConfig(selfHosted);
        renderPage();

        expect(screen.getByRole('alert')).toHaveTextContent('An account with this email address already exists.');
        expect(window.location.search).toBe('');
    });

    it('shows the instance name from the first render', () => {
        withInlineConfig(selfHosted);
        renderPage();

        expect(screen.getByText('Acme Tasks')).toBeInTheDocument();
        expect(screen.queryByText('Backlog.fyi')).not.toBeInTheDocument();
    });

    it('claims zero-data-retention AI only when the instance enforces it', () => {
        withInlineConfig(selfHosted);
        renderPage();
        expect(screen.getByText('No ads. No trackers. Encrypted at rest.')).toBeInTheDocument();
        cleanup();
        document.getElementById('app-config')?.remove();
        resetPublicConfigForTests();

        withInlineConfig({ ...selfHosted, aiZeroDataRetention: true });
        renderPage();
        expect(screen.getByText('No ads. No trackers. Encrypted at rest. ZDR AI.')).toBeInTheDocument();
    });

    it('signs in with a username and password', async () => {
        withInlineConfig(selfHosted);
        const user = { id: 'u1' };
        passwordLogin.mockResolvedValue(user);
        renderPage();

        fireEvent.click(await screen.findByRole('button', { name: /^Sign in/ }));
        fireEvent.change(screen.getByLabelText('Username'), { target: { value: ' alice ' } });
        fireEvent.change(screen.getByLabelText('Password'), { target: { value: 's3cret' } });
        fireEvent.submit(screen.getByLabelText('Password').closest('form')!);

        await waitFor(() => expect(setUser).toHaveBeenCalledWith(user));
        expect(passwordLogin).toHaveBeenCalledWith('alice', 's3cret');
    });

    it('shows an unlisted password form only at its own address', () => {
        const unlisted = { ...selfHosted, login: { ...selfHosted.login, password: false, google: true } };
        withInlineConfig(unlisted);
        renderPage();
        fireEvent.click(screen.getByRole('button', { name: /^Log in/ }));
        expect(screen.queryByLabelText('Username')).not.toBeInTheDocument();
        cleanup();

        window.history.replaceState(null, '', '/?login=password');
        renderPage();
        expect(screen.getByLabelText('Username')).toBeInTheDocument();
    });

    it('names a wrong password', async () => {
        withInlineConfig(selfHosted);
        passwordLogin.mockRejectedValue(new ApiError({
            status: 400, statusText: 'Bad Request', path: '/api/auth/password', userMessage: 'x', code: 'INVALID_CREDENTIALS',
        }));
        renderPage();

        fireEvent.click(await screen.findByRole('button', { name: /^Sign in/ }));
        fireEvent.change(screen.getByLabelText('Username'), { target: { value: 'alice' } });
        fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'nope' } });
        fireEvent.submit(screen.getByLabelText('Password').closest('form')!);

        expect(await screen.findByRole('alert')).toHaveTextContent('Wrong username or password.');
        expect(setUser).not.toHaveBeenCalled();
    });

    it('moves focus into the named dialog and back to the opener on Escape', async () => {
        withInlineConfig(selfHosted);
        renderPage();

        const signIn = await screen.findByRole('button', { name: /^Sign in/ });
        signIn.focus();
        fireEvent.click(signIn);

        const dialog = screen.getByRole('dialog', { name: 'Pick how you\'d like to continue' });
        expect(dialog).toContainElement(document.activeElement as HTMLElement);

        fireEvent.keyDown(window, { key: 'Escape' });
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
        expect(signIn).toHaveFocus();
    });

    it('keeps Tab inside the dialog', async () => {
        withInlineConfig(selfHosted);
        renderPage();
        fireEvent.click(await screen.findByRole('button', { name: /^Sign in/ }));

        const dialog = screen.getByRole('dialog');
        const close = screen.getByRole('button', { name: 'Close' });
        const controls = dialog.querySelectorAll<HTMLElement>('a[href], button, input');
        const last = controls[controls.length - 1];

        last.focus();
        fireEvent.keyDown(dialog, { key: 'Tab' });
        expect(close).toHaveFocus();

        fireEvent.keyDown(dialog, { key: 'Tab', shiftKey: true });
        expect(last).toHaveFocus();
    });

    it('announces a failed sandbox start even with the dialog closed', async () => {
        vi.spyOn(console, 'error').mockImplementation(() => {});
        demoLogin.mockRejectedValue(new Error('boom'));
        renderPage();

        fireEvent.click(screen.getByRole('button', { name: /no sign-up/ }));

        expect(await screen.findByRole('alert')).toBeInTheDocument();
        expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    });

    const renderConnecting = () =>
        render(<MemoryRouter><LoginPage next="/oauth2/authorize?client_id=x" connecting /></MemoryRouter>);

    it('says why on the way to connecting an app, without the sandbox or the pitch', () => {
        withInlineConfig({ ...selfHosted, login: { ...selfHosted.login, demo: true } });
        renderConnecting();

        expect(screen.getByRole('heading', { level: 1, name: 'Connect your AI app to Acme Tasks' })).toBeInTheDocument();
        expect(screen.queryByRole('button', { name: /Start now/i })).not.toBeInTheDocument();
        expect(screen.queryAllByRole('heading', { level: 2 })).toHaveLength(0);
        // Password users can't register, so nobody is promised an account.
        expect(screen.getByText('Acme Tasks is a personal task manager and weekly planner. Sign in to start.')).toBeInTheDocument();
    });

    it('offers the sign-in methods on the connect page itself, returning to the authorization', () => {
        withInlineConfig({
            ...selfHosted,
            registrationOpen: true,
            login: { telegram: true, google: true, email: true, password: true, demo: false },
        });
        renderConnecting();

        expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
        expect(screen.queryByRole('button', { name: /^Log in/ })).not.toBeInTheDocument();
        for (const name of [/Google/, /Telegram/]) {
            const href = screen.getByRole('link', { name }).getAttribute('href')!;
            expect(new URL(href, 'http://localhost').searchParams.get('next')).toBe('/oauth2/authorize?client_id=x');
        }
        expect(screen.getByLabelText('Username')).toBeInTheDocument();
        fireEvent.click(screen.getByRole('button', { name: /email/i }));
        expect(screen.getByLabelText('Email address')).toBeInTheDocument();
    });

    it('invites a newcomer on the way to connecting to create an account', () => {
        withInlineConfig({ ...selfHosted, registrationOpen: true, login: { ...selfHosted.login, email: true } });
        renderConnecting();

        expect(screen.getByText(/Sign in or create a free account to start\./)).toBeInTheDocument();
    });

    it('keeps the hosted landing page when there is no usable inline config', () => {
        vi.spyOn(console, 'error').mockImplementation(() => {});
        withInlineConfig('{{json config}}');
        renderPage();

        expect(screen.getByRole('button', { name: /no sign-up/ })).toBeInTheDocument();
        expect(screen.getByText('Backlog.fyi')).toBeInTheDocument();
    });

    describe('after a session ended on its own', () => {
        const hosted: PublicConfig = {
            ...selfHosted,
            login: { telegram: true, google: true, email: true, password: false, demo: true },
            registrationOpen: true,
        };
        const remember = (value: object) => localStorage.setItem('backlog.lastSignIn', JSON.stringify(value));

        it('greets a first-time visitor without the note', () => {
            withInlineConfig(hosted);
            renderPage();
            expect(screen.queryByText(/your session ended/i)).toBeNull();
        });

        it('offers the method used last as a one-click way back in', () => {
            withInlineConfig(hosted);
            remember({ method: 'google', claimed: true });
            renderPage();

            expect(screen.getByText(/signed out because your session ended/i)).toBeInTheDocument();
            const again = screen.getByRole('link', { name: /sign in again/i });
            expect(again.getAttribute('href')).toMatch(/^\/api\/auth\/google\/start\?/);
        });

        it('leaves the note out on the way to connecting an app', () => {
            withInlineConfig(hosted);
            remember({ method: 'google', claimed: true });
            renderConnecting();

            expect(screen.queryByText(/your session ended/i)).toBeNull();
        });

        it('marks the method used last in the sign-in menu', async () => {
            withInlineConfig(hosted);
            remember({ method: 'telegram', claimed: true });
            renderPage();
            fireEvent.click(screen.getByRole('button', { name: /^Log in/i }));

            const telegram = await screen.findByRole('link', { name: /Telegram/ });
            expect(telegram).toHaveTextContent(/last used/i);
            expect(screen.getByRole('link', { name: /Google/ })).not.toHaveTextContent(/last used/i);
        });

        it('opens the menu at the email form for an email sign-in', async () => {
            withInlineConfig(hosted);
            remember({ method: 'email', claimed: true });
            renderPage();
            fireEvent.click(screen.getByRole('button', { name: /sign in again/i }));

            expect(await screen.findByRole('textbox', { name: /email address/i })).toBeInTheDocument();
        });

        it('tells a sandbox user there is no way back, without a sign-in button', () => {
            withInlineConfig(hosted);
            remember({ method: 'demo', claimed: false });
            renderPage();

            expect(screen.getByText(/sandbox session ended/i)).toBeInTheDocument();
            expect(screen.queryByRole('link', { name: /sign in again/i })).toBeNull();
            expect(screen.queryByRole('button', { name: /sign in again/i })).toBeNull();
        });

        it('forgets the visitor once the note is dismissed', () => {
            withInlineConfig(hosted);
            remember({ method: 'google', claimed: true });
            renderPage();
            fireEvent.click(screen.getByRole('button', { name: /dismiss/i }));

            expect(screen.queryByText(/your session ended/i)).toBeNull();
            expect(localStorage.getItem('backlog.lastSignIn')).toBeNull();
        });
    });
});
