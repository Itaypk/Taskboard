import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ConnectedApps } from './ConnectedApps';

const { fetchConnectedApps, disconnectConnectedApp } = vi.hoisted(() => ({
  fetchConnectedApps: vi.fn(),
  disconnectConnectedApp: vi.fn(),
}));

vi.mock('../api', async () => {
  const actual = await vi.importActual<typeof import('../api')>('../api');
  return { ...actual, fetchConnectedApps, disconnectConnectedApp };
});

const claude = {
  id: 'grant-1',
  clientName: 'Claude',
  clientHost: 'claude.ai',
  localApp: false,
  scope: 'write' as const,
  connectedAt: '2026-12-01T10:00:00Z',
  lastUsedAt: '2026-12-20T10:00:00Z',
  endedAt: null,
};

const localTool = {
  ...claude,
  id: 'grant-2',
  clientName: null,
  clientHost: null,
  localApp: true,
  scope: 'read' as const,
  lastUsedAt: null,
  endedAt: '2026-12-19T10:00:00Z',
};

describe('ConnectedApps', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    fetchConnectedApps.mockResolvedValue([claude, localTool]);
    disconnectConnectedApp.mockResolvedValue(undefined);
  });

  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  it('lists each app with where it comes from and what it may do', async () => {
    render(<ConnectedApps />);

    expect(await screen.findByText('Claude')).toBeInTheDocument();
    expect(screen.getByText(/claude\.ai · Read and write · connected .* · last used/)).toBeInTheDocument();
    // No name and a loopback redirect: a generic label, and the end date instead of last use.
    expect(screen.getByText('An unnamed app')).toBeInTheDocument();
    expect(screen.getByText(/app on your computer · Read only · connected .* · stopped working/)).toBeInTheDocument();
  });

  it('says so when nothing is connected', async () => {
    fetchConnectedApps.mockResolvedValue([]);
    render(<ConnectedApps />);

    expect(await screen.findByText('No apps connected yet.')).toBeInTheDocument();
  });

  it('disconnects a live app only after confirming', async () => {
    const confirm = vi.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValueOnce(true);
    render(<ConnectedApps />);

    fireEvent.click(await screen.findByRole('button', { name: 'Disconnect' }));
    expect(disconnectConnectedApp).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'Disconnect' }));
    await waitFor(() => expect(screen.queryByText('Claude')).not.toBeInTheDocument());
    expect(disconnectConnectedApp).toHaveBeenCalledWith('grant-1');
    expect(confirm).toHaveBeenCalledTimes(2);
  });

  it('removes an ended connection without asking', async () => {
    const confirm = vi.spyOn(window, 'confirm');
    render(<ConnectedApps />);

    fireEvent.click(await screen.findByRole('button', { name: 'Remove' }));

    await waitFor(() => expect(screen.queryByText('An unnamed app')).not.toBeInTheDocument());
    expect(disconnectConnectedApp).toHaveBeenCalledWith('grant-2');
    expect(confirm).not.toHaveBeenCalled();
  });

  it('keeps the app and explains when disconnecting fails', async () => {
    vi.spyOn(window, 'confirm').mockReturnValue(true);
    disconnectConnectedApp.mockRejectedValue(new Error('boom'));
    render(<ConnectedApps />);

    fireEvent.click(await screen.findByRole('button', { name: 'Disconnect' }));

    expect(await screen.findByText('Could not disconnect the app. Please try again.')).toBeInTheDocument();
    expect(screen.getByText('Claude')).toBeInTheDocument();
  });
});
