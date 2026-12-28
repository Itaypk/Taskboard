import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError, type TaskImportReport } from '../api';
import { TaskImportDialog } from './TaskImportDialog';

const { fetchBoards, importTasks } = vi.hoisted(() => ({
  fetchBoards: vi.fn(),
  importTasks: vi.fn(),
}));

vi.mock('../api', async () => {
  const actual = await vi.importActual<typeof import('../api')>('../api');
  return { ...actual, fetchBoards, importTasks };
});

const file = new File(['TYPE,CONTENT\ntask,Buy milk\n'], 'Household.csv', { type: 'text/csv' });

const newBoardSummary: TaskImportReport = {
  imported: false,
  format: 'todoist-csv',
  target: 'NEW_BOARD',
  boardId: null,
  boardName: 'Household',
  tasks: 5,
  duplicates: 0,
  tasksWithLeftovers: 2,
  truncatedTasks: 0,
  newCategories: ['Imported', 'Home'],
  newTags: ['errands'],
  duplicateTitles: [],
  leftoverTitles: ['Renew passport', 'Water plants'],
  truncatedTitles: [],
};

const existingBoardSummary: TaskImportReport = {
  ...newBoardSummary,
  target: 'EXISTING_BOARD',
  boardId: 'board-1',
  boardName: 'Home',
  tasks: 3,
  duplicates: 2,
  newCategories: [],
  duplicateTitles: ['Renew passport', 'Book dentist'],
};

function renderDialog() {
  const props = { onImported: vi.fn(), onFailed: vi.fn(), onClose: vi.fn() };
  render(<TaskImportDialog file={file} format="todoist-csv" {...props} />);
  return props;
}

describe('TaskImportDialog', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    fetchBoards.mockResolvedValue([
      { id: 'board-1', name: 'Home', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z', memberCount: 1, mascot: 'default', isDefault: false },
    ]);
  });

  afterEach(cleanup);

  it('summarizes the file for a new board named after it, then imports with that name', async () => {
    importTasks.mockResolvedValueOnce(newBoardSummary);
    const props = renderDialog();

    expect(await screen.findByText('Household.csv has 5 tasks.')).toBeInTheDocument();
    expect(screen.getByLabelText('Board name')).toHaveValue('Household');
    expect(screen.getByText('New categories: Imported, Home')).toBeInTheDocument();
    expect(screen.getByText(/2 tasks have details with no matching field/)).toBeInTheDocument();
    expect(importTasks).toHaveBeenCalledWith(file, { format: 'todoist-csv', boardId: undefined, confirm: false });

    const imported = { ...newBoardSummary, imported: true, boardId: 'new-board', boardName: 'Chores' };
    importTasks.mockResolvedValueOnce(imported);
    fireEvent.change(screen.getByLabelText('Board name'), { target: { value: 'Chores' } });
    fireEvent.click(screen.getByRole('button', { name: 'Import 5 tasks' }));

    await waitFor(() => expect(props.onImported).toHaveBeenCalledWith(imported));
    expect(importTasks).toHaveBeenLastCalledWith(file, {
      format: 'todoist-csv', boardId: undefined, boardName: 'Chores', includeDuplicates: false, confirm: true,
    });
  });

  it('re-checks against an existing board and counts duplicates only when included', async () => {
    importTasks.mockResolvedValueOnce(newBoardSummary).mockResolvedValueOnce(existingBoardSummary);
    renderDialog();
    await screen.findByText('Household.csv has 5 tasks.');
    await screen.findByRole('option', { name: 'Home' });

    fireEvent.change(screen.getByLabelText('Import into'), { target: { value: 'board-1' } });

    expect(await screen.findByText('2 are already on this board (same title and date).')).toBeInTheDocument();
    expect(importTasks).toHaveBeenLastCalledWith(file, { format: 'todoist-csv', boardId: 'board-1', confirm: false });
    expect(screen.queryByLabelText('Board name')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Import 3 tasks' })).toBeEnabled();

    fireEvent.click(screen.getByLabelText('Import them anyway'));

    expect(screen.getByRole('button', { name: 'Import 5 tasks' })).toBeEnabled();
  });

  it('hands a file that can\'t be imported to the result dialog', async () => {
    importTasks.mockRejectedValueOnce(new ApiError({
      status: 400, statusText: 'Bad Request', path: '/api/v1/imports', userMessage: 'No tasks', code: 'NO_TASKS',
    }));
    const props = renderDialog();

    await waitFor(() => expect(props.onFailed).toHaveBeenCalledWith({ category: 'NO_TASKS' }));
  });

  it('keeps the dialog open with the limit message when the import is over a limit', async () => {
    importTasks.mockResolvedValueOnce(newBoardSummary).mockRejectedValueOnce(new ApiError({
      status: 409, statusText: 'Conflict', path: '/api/v1/imports',
      userMessage: 'You\'ve reached the limit of 10 boards. Leave or delete a board first.', code: 'BOARD_LIMIT_REACHED',
    }));
    const props = renderDialog();
    fireEvent.click(await screen.findByRole('button', { name: 'Import 5 tasks' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('limit of 10 boards');
    expect(props.onImported).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Import 5 tasks' })).toBeEnabled();
  });
});
