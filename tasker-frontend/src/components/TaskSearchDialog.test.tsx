import { act, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Board, TaskSearchHit } from '../api';
import type { Task } from '../types';
import { TaskSearchDialog } from './TaskSearchDialog';

const { searchTasks, fetchRecentlyDone } = vi.hoisted(() => ({ searchTasks: vi.fn(), fetchRecentlyDone: vi.fn() }));

vi.mock('../api', async () => {
  const actual = await vi.importActual<typeof import('../api')>('../api');
  return { ...actual, searchTasks, fetchRecentlyDone };
});

const board = (id: string, name: string): Board => ({
  id, name, role: 'OWNER', createdAt: '2026-01-01T00:00:00Z', memberCount: 1, mascot: 'pineapple', isDefault: false, aiEnabled: true, externalAiEnabled: true, aiNotice: false,
});
const hit = (id: string, boardId: string, over: Partial<Task>): TaskSearchHit => ({
  boardId,
  task: {
    id, title: id, status: 'todo', categoryId: 'c', tags: [], sortKey: id, createdAt: '2026-01-01T00:00:00Z', ...over,
  },
});

const passport = hit('t1', 'b1', { title: 'Renew passport' });
const office = hit('t2', 'b2', { title: 'Call the office', status: 'archived', description: 'Ask about the **passport** fee' });

async function renderDialog() {
  const onOpenTask = vi.fn();
  const onClose = vi.fn();
  render(<TaskSearchDialog boards={[board('b1', 'Home'), board('b2', 'Work')]} onOpenTask={onOpenTask} onClose={onClose} />);
  await act(() => vi.advanceTimersByTimeAsync(0));
  return { onOpenTask, onClose, input: screen.getByRole('combobox', { name: 'Search all tasks' }) };
}

async function type(input: HTMLElement, value: string, wait = 300) {
  fireEvent.change(input, { target: { value } });
  await act(() => vi.advanceTimersByTimeAsync(wait));
}

describe('TaskSearchDialog', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.clearAllMocks();
    fetchRecentlyDone.mockResolvedValue([hit('t9', 'b1', { title: 'Pay rent', status: 'done' })]);
    searchTasks.mockResolvedValue({ hits: [passport, office], truncated: false });
  });
  afterEach(() => { vi.useRealTimers(); });

  it('lists recently done tasks until something is typed', async () => {
    const { input } = await renderDialog();
    expect(input).toHaveFocus();
    expect(screen.getByRole('option', { name: /Pay rent/ })).toBeInTheDocument();
    await type(input, 'p');
    expect(searchTasks).not.toHaveBeenCalled();
    await type(input, 'pa');
    expect(screen.queryByRole('option', { name: /Pay rent/ })).not.toBeInTheDocument();
  });

  it('searches once typing pauses, and says where each task is and why it matched', async () => {
    const { input } = await renderDialog();
    await type(input, 'pass', 100);
    await type(input, 'passport');
    expect(searchTasks).toHaveBeenCalledExactlyOnceWith('passport');
    expect(screen.getByRole('option', { name: /Renew passport.*Home/ })).toBeInTheDocument();
    const archived = screen.getByRole('option', { name: /Call the office/ });
    expect(archived).toHaveTextContent('Work');
    expect(archived).toHaveTextContent('Archived');
    expect(archived).toHaveTextContent('Ask about the passport fee');
  });

  it('opens the highlighted task with the keyboard', async () => {
    const { input, onOpenTask } = await renderDialog();
    await type(input, 'passport');
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    expect(screen.getByRole('option', { name: /Call the office/ })).toHaveAttribute('aria-selected', 'true');
    fireEvent.keyDown(input, { key: 'Enter' });
    expect(onOpenTask).toHaveBeenCalledWith(office);
  });

  it('ignores Enter while the results are for an older query', async () => {
    const { input, onOpenTask } = await renderDialog();
    await type(input, 'passport');
    await type(input, 'passport photo', 50);
    fireEvent.keyDown(input, { key: 'Enter' });
    expect(onOpenTask).not.toHaveBeenCalled();
  });

  it('tells no results from a failure', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    const { input } = await renderDialog();
    searchTasks.mockResolvedValue({ hits: [], truncated: false });
    await type(input, 'zebra');
    expect(screen.getByRole('status')).toHaveTextContent('No tasks found');
    searchTasks.mockRejectedValue(new Error('offline'));
    await type(input, 'zebras');
    expect(screen.getByRole('status')).toHaveTextContent("Search didn't work");
  });
});
