import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { Task } from './types';

const api = vi.hoisted(() => ({
  fetchBoards: vi.fn(),
  fetchUserSettings: vi.fn(),
  fetchCurrentPlan: vi.fn(),
  fetchCategories: vi.fn(),
  fetchTags: vi.fn(),
  fetchTasks: vi.fn(),
  fetchSync: vi.fn(),
  updateTask: vi.fn(),
  deleteTask: vi.fn(),
}));

vi.mock('./api', async () => {
  const actual = await vi.importActual<typeof import('./api')>('./api');
  return { ...actual, ...api };
});
vi.mock('./auth/AuthContext', () => ({
  useAuth: () => ({ state: { status: 'authenticated', user: { id: 'user-1', claimed: true } } }),
}));

import Board from './Board';

const task = (id: string, title: string, over: Partial<Task> = {}): Task => ({
  id, title, status: 'todo', categoryId: 'cat-1', tags: [], sortKey: id, createdAt: '2026-01-01T00:00:00Z', version: 3, ...over,
});

const open = task('open-1', 'Water the plants');
const archived = task('old-1', 'Renew passport', { status: 'archived', description: 'Bring the old one' });

beforeEach(() => {
  vi.clearAllMocks();
  localStorage.clear();
  api.fetchBoards.mockResolvedValue([
    { id: 'board-1', name: 'Home', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z', memberCount: 1, mascot: 'pineapple' },
  ]);
  api.fetchUserSettings.mockResolvedValue({});
  api.fetchCurrentPlan.mockResolvedValue(null);
  api.fetchCategories.mockResolvedValue([{ id: 'cat-1', label: 'Errands', swatchId: 'butter' }]);
  api.fetchTags.mockResolvedValue([]);
  api.fetchSync.mockResolvedValue({ appVersion: '1' });
  api.fetchTasks.mockImplementation(async (_board: string, status: string) => (status === 'archived' ? [archived] : [open]));
  api.updateTask.mockImplementation(async (_board: string, id: string, payload: Partial<Task>) => ({ ...archived, ...payload, id }));
  api.deleteTask.mockResolvedValue(undefined);
});

async function openArchivedTask() {
  render(<MemoryRouter><Board onSignOut={vi.fn()} /></MemoryRouter>);
  fireEvent.click(await screen.findByRole('radio', { name: 'All' }));
  fireEvent.click(await screen.findByRole('button', { name: 'Show archived' }));
  fireEvent.click(await screen.findByText('Renew passport'));
  return screen.findByRole('dialog', { name: 'Task details' });
}

describe('Board: archived tasks', () => {
  it('opens an archived task with its content', async () => {
    const drawer = await openArchivedTask();
    expect(within(drawer).getByDisplayValue('Renew passport')).toBeInTheDocument();
  });

  it('unarchives from the drawer', async () => {
    const drawer = await openArchivedTask();
    fireEvent.click(within(drawer).getByRole('button', { name: /Unarchive/ }));
    await waitFor(() => expect(api.updateTask).toHaveBeenCalledWith(
      'board-1', 'old-1', expect.objectContaining({ title: 'Renew passport', status: 'todo' }), expect.anything(),
    ));
  });

  it('shows a saved edit, and keeps the task archived', async () => {
    const drawer = await openArchivedTask();
    fireEvent.change(within(drawer).getByDisplayValue('Renew passport'), { target: { value: 'Renew both passports' } });
    fireEvent.click(within(drawer).getByRole('button', { name: 'Save' }));
    expect(await screen.findByText('Renew both passports')).toBeInTheDocument();
    expect(api.updateTask.mock.calls[0][2]).toMatchObject({ status: 'archived' });
  });

  it('offers to unarchive, not to complete, from the context menu, and deletes from the list', async () => {
    await openArchivedTask();
    fireEvent.contextMenu(screen.getByText('Renew passport'));
    expect(await screen.findByRole('menuitem', { name: 'Unarchive' })).toBeInTheDocument();
    expect(screen.queryByRole('menuitem', { name: 'Mark done' })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('menuitem', { name: 'Delete' }));
    fireEvent.click(within(await screen.findByRole('alertdialog', { name: 'Delete task' })).getByRole('button', { name: 'Delete' }));
    await waitFor(() => expect(screen.queryByText('Renew passport')).not.toBeInTheDocument());
  });
});
