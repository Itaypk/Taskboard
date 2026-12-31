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
  searchTasks: vi.fn(),
  fetchRecentlyDone: vi.fn(),
  fetchMembers: vi.fn(),
  setDefaultBoard: vi.fn(),
  updateBoard: vi.fn(),
  dismissBoardAiNotice: vi.fn(),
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
    { id: 'board-1', name: 'Home', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z', memberCount: 1, mascot: 'pineapple', isDefault: false, aiEnabled: true, externalAiEnabled: true },
  ]);
  api.fetchUserSettings.mockResolvedValue({});
  api.fetchCurrentPlan.mockResolvedValue(null);
  api.fetchCategories.mockResolvedValue([{ id: 'cat-1', label: 'Errands', swatchId: 'butter' }]);
  api.fetchTags.mockResolvedValue([]);
  api.fetchSync.mockResolvedValue({ appVersion: '1' });
  api.fetchTasks.mockImplementation(async (_board: string, status: string) => (status === 'archived' ? [archived] : [open]));
  api.updateTask.mockImplementation(async (_board: string, id: string, payload: Partial<Task>) => ({ ...archived, ...payload, id }));
  api.deleteTask.mockResolvedValue(undefined);
  api.fetchRecentlyDone.mockResolvedValue([]);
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

describe('Board: menu', () => {
  it('names shared and private boards, and refreshes the open-task counts when it opens', async () => {
    const boards = (homeCount: number) => [
      { id: 'board-1', name: 'Home', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z', memberCount: 3, mascot: 'pineapple', isDefault: true, aiEnabled: false, externalAiEnabled: true, openTaskCount: homeCount },
      { id: 'board-2', name: 'Work', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z', memberCount: 1, mascot: 'pineapple', isDefault: false, aiEnabled: true, externalAiEnabled: true, openTaskCount: 1 },
    ];
    api.fetchMembers.mockResolvedValue([]);
    api.fetchBoards.mockResolvedValueOnce(boards(5)).mockResolvedValue(boards(4));
    render(<MemoryRouter><Board onSignOut={vi.fn()} /></MemoryRouter>);
    fireEvent.click(await screen.findByRole('button', { name: /Current board: Home/ }));

    expect(await screen.findByRole('menuitemradio', { name: 'Home, Default board, 3 members, AI on, 4 open tasks' })).toBeChecked();
    expect(screen.getByRole('menuitemradio', { name: 'Work, Private, 1 open task' })).not.toBeChecked();
  });

  it('makes a board the default from its settings, also for a member who does not own it', async () => {
    const boards = (defaultId: string) => ['board-1', 'board-2'].map(id => ({
      id, name: id === 'board-1' ? 'Home' : 'Work', role: 'MEMBER', createdAt: '2026-01-01T00:00:00Z',
      memberCount: 2, mascot: 'pineapple', isDefault: id === defaultId,
    }));
    api.fetchMembers.mockResolvedValue([]);
    api.setDefaultBoard.mockResolvedValue(undefined);
    api.fetchBoards.mockResolvedValue(boards('board-2'));
    render(<MemoryRouter><Board onSignOut={vi.fn()} /></MemoryRouter>);
    fireEvent.click(await screen.findByRole('button', { name: /Current board: Home/ }));
    fireEvent.click(screen.getByRole('menuitem', { name: /Board settings…/ }));
    api.fetchBoards.mockResolvedValue(boards('board-1'));
    fireEvent.click(screen.getByRole('button', { name: 'Make this my default board' }));

    expect(await screen.findByText(/This is your default board/)).toBeInTheDocument();
    expect(api.setDefaultBoard).toHaveBeenCalledWith('board-1');
    expect(screen.queryByRole('button', { name: 'Make this my default board' })).not.toBeInTheDocument();
  });
});

describe('Board: AI access', () => {
  const shared = (over: object) => ({
    id: 'board-1', name: 'Team', role: 'MEMBER', createdAt: '2026-01-01T00:00:00Z', memberCount: 3, mascot: 'pineapple',
    isDefault: true, aiEnabled: true, externalAiEnabled: true, aiNotice: false, ...over,
  });
  const assistants = { name: 'Connected assistants (MCP) can read this board' };

  beforeEach(() => {
    api.fetchMembers.mockResolvedValue([]);
    api.dismissBoardAiNotice.mockResolvedValue(undefined);
  });

  it('tells a member that an owner turned AI on, until dismissed, and shows switches they cannot change', async () => {
    api.fetchBoards.mockResolvedValue([shared({ aiNotice: true })]);
    render(<MemoryRouter><Board onSignOut={vi.fn()} /></MemoryRouter>);
    expect(await screen.findByText(/An owner turned AI on for this board/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'See what can read it' }));
    expect(screen.getByRole('checkbox', assistants)).toBeChecked();
    expect(screen.getByRole('checkbox', assistants)).toBeDisabled();

    fireEvent.click(screen.getByRole('button', { name: 'Got it' }));
    expect(api.dismissBoardAiNotice).toHaveBeenCalledWith('board-1');
    expect(screen.queryByText(/An owner turned AI on/)).not.toBeInTheDocument();
  });

  it('lets an owner turn it off, sending only what changed', async () => {
    api.fetchBoards.mockResolvedValue([shared({ role: 'OWNER' })]);
    api.updateBoard.mockResolvedValue(shared({ role: 'OWNER', externalAiEnabled: false }));
    render(<MemoryRouter><Board onSignOut={vi.fn()} /></MemoryRouter>);
    fireEvent.click(await screen.findByRole('button', { name: /Current board: Team/ }));
    fireEvent.click(screen.getByRole('menuitem', { name: /Board settings/ }));
    const dialog = within(screen.getByRole('dialog', { name: 'Board settings' }));
    fireEvent.click(dialog.getByRole('checkbox', assistants));
    fireEvent.click(dialog.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(api.updateBoard).toHaveBeenCalledWith('board-1', { externalAiEnabled: false }));
  });
});

describe('Board: search', () => {
  const found = task('far-1', 'File the tax return', { status: 'done', description: 'Folder in the attic' });

  beforeEach(() => {
    api.fetchBoards.mockResolvedValue([
      { id: 'board-1', name: 'Home', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z', memberCount: 1, mascot: 'pineapple', isDefault: false, aiEnabled: true, externalAiEnabled: true },
      { id: 'board-2', name: 'Work', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z', memberCount: 1, mascot: 'pineapple', isDefault: false, aiEnabled: true, externalAiEnabled: true },
    ]);
    api.searchTasks.mockResolvedValue({ hits: [{ boardId: 'board-2', task: found }], truncated: false });
  });

  it('opens a task from another board, though that board only lists open tasks', async () => {
    render(<MemoryRouter><Board onSignOut={vi.fn()} /></MemoryRouter>);
    await screen.findByText('Water the plants');
    fireEvent.click(screen.getByRole('button', { name: /Current board: Home/ }));
    expect(screen.getByRole('menuitem', { name: /Search all tasks/ })).toBeInTheDocument();
    fireEvent.keyDown(document.body, { key: '/' });
    expect(screen.queryByRole('menuitem', { name: /Search all tasks/ })).not.toBeInTheDocument();
    fireEvent.change(screen.getByRole('combobox', { name: 'Search all tasks' }), { target: { value: 'tax' } });
    fireEvent.click(await screen.findByRole('option', { name: /File the tax return/ }));

    const drawer = await screen.findByRole('dialog', { name: 'Task details' });
    expect(within(drawer).getByDisplayValue('File the tax return')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Current board: Work/ })).toBeInTheDocument();
    expect(screen.queryByRole('combobox', { name: 'Search all tasks' })).not.toBeInTheDocument();

    // Another dialog is open now, so the hotkey stays out of its way.
    fireEvent.keyDown(document.body, { key: 'k', code: 'KeyK', ctrlKey: true });
    expect(screen.queryByRole('combobox', { name: 'Search all tasks' })).not.toBeInTheDocument();

    fireEvent.click(within(drawer).getByRole('button', { name: /Mark to-do/ }));
    await waitFor(() => expect(api.updateTask).toHaveBeenCalledWith(
      'board-2', 'far-1', expect.objectContaining({ status: 'todo' }), expect.anything(),
    ));
  });
});
