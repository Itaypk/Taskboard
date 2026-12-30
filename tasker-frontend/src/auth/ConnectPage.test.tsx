import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { OAuthConsentDetails } from '../api';

const { auth, fetchOAuthConsent, answerOAuthConsent } = vi.hoisted(() => ({
    auth: { state: { status: 'authenticated' } as { status: string } },
    fetchOAuthConsent: vi.fn(),
    answerOAuthConsent: vi.fn(),
}));

vi.mock('./AuthContext', () => ({
    useAuth: () => ({ state: auth.state, setUser: vi.fn(), refresh: vi.fn() }),
}));

vi.mock('../api', async () => {
    const actual = await vi.importActual<typeof import('../api')>('../api');
    return { ...actual, fetchOAuthConsent, answerOAuthConsent };
});

vi.mock('./LoginPage', () => ({
    LoginPage: ({ next, connecting }: { next?: string; connecting?: boolean }) => (
        <div data-testid="login" data-connecting={String(connecting)}>{next}</div>
    ),
}));

import { ConnectPage } from './ConnectPage';
import { authorizationNext, leavePage } from './connectFlow';

const details: OAuthConsentDetails = {
    clientName: 'Claude Code',
    clientHost: 'claude.ai',
    documentHost: null,
    localApp: false,
    requestedScope: 'write',
    claimed: true,
    aiEnabled: true,
};

function renderAt(search: string) {
    window.history.replaceState(null, '', `/connect${search}`);
    render(<MemoryRouter><ConnectPage /></MemoryRouter>);
}

const assign = vi.spyOn(leavePage, 'assign').mockImplementation(() => {});
const replace = vi.spyOn(leavePage, 'replace').mockImplementation(() => {});

beforeEach(() => {
    vi.clearAllMocks();
    auth.state = { status: 'authenticated' };
});
afterEach(() => {
    cleanup();
});

describe('authorizationNext', () => {
    it('accepts only the authorization endpoint', () => {
        expect(authorizationNext('/oauth2/authorize?client_id=x')).toBe('/oauth2/authorize?client_id=x');
        expect(authorizationNext('/settings')).toBeNull();
        expect(authorizationNext('//evil.example/oauth2/authorize?x')).toBeNull();
        expect(authorizationNext(null)).toBeNull();
    });
});

describe('ConnectPage', () => {
    const at = renderAt;

    it('asks a signed-out visitor to sign in, returning to the authorization', () => {
        auth.state = { status: 'unauthenticated' };
        at('?next=' + encodeURIComponent('/oauth2/authorize?client_id=x'));

        expect(screen.getByTestId('login').textContent).toBe('/oauth2/authorize?client_id=x');
        expect(screen.getByTestId('login').dataset.connecting).toBe('true');
    });

    it('goes back to the authorization once signed in', () => {
        at('?next=' + encodeURIComponent('/oauth2/authorize?client_id=x'));

        expect(replace).toHaveBeenCalledWith('/oauth2/authorize?client_id=x');
    });

    it('shows who is asking, offers scopes up to the requested one, and sends the choice', async () => {
        fetchOAuthConsent.mockResolvedValue(details);
        answerOAuthConsent.mockResolvedValue('https://claude.ai/callback?code=c');
        at('?client_id=cid&state=st&scope=read%20write');

        expect(await screen.findByText('claude.ai')).toBeTruthy();
        const radios = screen.getAllByRole('radio') as HTMLInputElement[];
        expect(radios.map(r => r.value)).toEqual(['read', 'write']);
        expect(radios[1].checked).toBe(true);

        fireEvent.click(radios[0]);
        fireEvent.click(screen.getByRole('button', { name: 'Allow' }));

        await waitFor(() => expect(assign).toHaveBeenCalledWith('https://claude.ai/callback?code=c'));
        expect(answerOAuthConsent).toHaveBeenCalledWith('cid', 'st', 'read');
    });

    it('denies without a scope', async () => {
        fetchOAuthConsent.mockResolvedValue(details);
        answerOAuthConsent.mockResolvedValue('https://claude.ai/callback?error=access_denied');
        at('?client_id=cid&state=st');

        fireEvent.click(await screen.findByRole('button', { name: "Don't allow" }));

        await waitFor(() => expect(answerOAuthConsent).toHaveBeenCalledWith('cid', 'st', undefined));
    });

    it('asks an unclaimed account to save itself first, offering only to deny', async () => {
        fetchOAuthConsent.mockResolvedValue({ ...details, claimed: false });
        at('?client_id=cid&state=st');

        expect(await screen.findByRole('button', { name: "Don't allow" })).toBeTruthy();
        expect(screen.queryByRole('button', { name: 'Allow' })).toBeNull();
        expect(screen.queryAllByRole('radio')).toHaveLength(0);
    });

    it('offers only to deny while AI access is off, and says where to turn it on', async () => {
        fetchOAuthConsent.mockResolvedValue({ ...details, aiEnabled: false });
        at('?client_id=cid&state=st');

        expect(await screen.findByText(/Connected assistants are turned off/)).toBeInTheDocument();
        expect(screen.getByRole('link', { name: /Open AI settings/ })).toHaveAttribute('href', '/settings/ai');
        expect(screen.getByRole('button', { name: "Don't allow" })).toBeInTheDocument();
        expect(screen.queryByRole('button', { name: 'Allow' })).toBeNull();
    });

    it('names both hosts when the app is described somewhere other than where the access goes', async () => {
        fetchOAuthConsent.mockResolvedValue({ ...details, clientHost: 'client.example', documentHost: 'pages.example' });
        at('?client_id=cid&state=st');

        expect(await screen.findByText('client.example')).toBeInTheDocument();
        expect(screen.getByText('pages.example')).toBeInTheDocument();
    });

    it('explains an expired request', async () => {
        fetchOAuthConsent.mockRejectedValue(new Error('404'));
        at('?client_id=cid&state=st');

        expect(await screen.findByText('This request has expired')).toBeTruthy();
    });
});

describe('a request the server refused', () => {
    it('tells the user an unknown app has to connect again, signed in or not', () => {
        for (const status of ['authenticated', 'unauthenticated']) {
            auth.state = { status };
            renderAt('?error=unknown_client');
            expect(screen.getByRole('heading', { name: "This app isn't recognized" })).toBeInTheDocument();
            expect(screen.queryByTestId('login')).not.toBeInTheDocument();
            cleanup();
        }
        expect(fetchOAuthConsent).not.toHaveBeenCalled();
    });

    it('says any other refusal cannot be used', () => {
        renderAt('?error=invalid_request');
        expect(screen.getByRole('heading', { name: "This request can't be used" })).toBeInTheDocument();
    });
});
