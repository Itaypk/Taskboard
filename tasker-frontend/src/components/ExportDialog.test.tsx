import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Board, TaskExportSummary } from '../api';
import { ExportDialog } from './ExportDialog';

const { fetchTaskExportSummary, fetchBoards, exportAccount } = vi.hoisted(() => ({
  fetchTaskExportSummary: vi.fn(),
  fetchBoards: vi.fn(),
  exportAccount: vi.fn(),
}));

vi.mock('../api', async () => {
  const actual = await vi.importActual<typeof import('../api')>('../api');
  return { ...actual, fetchTaskExportSummary, fetchBoards, exportAccount };
});

const board = (id: string, name: string): Board => ({
  id, name, role: 'OWNER', createdAt: '2026-01-01T00:00:00Z', memberCount: 1, mascot: 'pineapple', isDefault: false, aiEnabled: true, externalAiEnabled: true, aiNotice: false,
});

const boards = [board('board-0', 'My tasks'), board('board-1', 'Household')];

const summary: TaskExportSummary = {
  format: 'todoist-csv',
  fileName: 'Household.csv',
  tasks: 12,
  warnings: [
    { code: 'CLOSED_TASKS_LEFT_OUT', count: 3, examples: ['Fix the gate'] },
    { code: 'TAGS_RENAMED', count: 1, examples: ['waiting for'] },
  ],
};

function renderBoardExport() {
  const onClose = vi.fn();
  render(<ExportDialog initialChoice="todoist-csv" boardId="board-1" onClose={onClose} />);
  return onClose;
}

describe('ExportDialog', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    fetchBoards.mockResolvedValue(boards);
  });
  afterEach(cleanup);

  it('from the board menu: shows what the board file holds and what Todoist changes, and links the download', async () => {
    fetchTaskExportSummary.mockResolvedValue(summary);
    const onClose = renderBoardExport();

    expect(screen.getByRole('radio', { name: /Todoist/ })).toBeChecked();
    expect(await screen.findByText(/12 open tasks will go into Household\.csv/)).toBeInTheDocument();
    expect(fetchTaskExportSummary).toHaveBeenCalledWith('board-1', 'todoist-csv');
    expect(screen.getByLabelText('Board')).toHaveValue('board-1');
    expect(screen.getByText(/3 done or archived tasks are left out/)).toBeInTheDocument();
    expect(screen.getByText('waiting for')).toBeInTheDocument();
    // Only the examples shown so far; the rest are counted.
    expect(screen.getByText('and 2 more')).toBeInTheDocument();

    const download = screen.getByRole('link', { name: 'Download' });
    expect(download).toHaveAttribute('href', '/api/v1/boards/board-1/export?format=todoist-csv');
    expect(download).toHaveAttribute('download', 'Household.csv');
    fireEvent.click(download);
    expect(onClose).toHaveBeenCalled();
  });

  it('summarizes another board when one is picked', async () => {
    fetchTaskExportSummary.mockResolvedValue(summary);
    renderBoardExport();
    const select = await screen.findByLabelText('Board');

    fetchTaskExportSummary.mockResolvedValue({ ...summary, fileName: 'My-tasks.csv', tasks: 4, warnings: [] });
    fireEvent.change(select, { target: { value: 'board-0' } });

    expect(await screen.findByText(/4 open tasks will go into My-tasks\.csv/)).toBeInTheDocument();
    expect(fetchTaskExportSummary).toHaveBeenLastCalledWith('board-0', 'todoist-csv');
    expect(screen.getByRole('link', { name: 'Download' }))
      .toHaveAttribute('href', '/api/v1/boards/board-0/export?format=todoist-csv');
  });

  it('offers no download for a board without open tasks', async () => {
    fetchTaskExportSummary.mockResolvedValue({ ...summary, tasks: 0, warnings: [] });
    renderBoardExport();

    expect(await screen.findByText('This board has no open tasks to export.')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Download' })).not.toBeInTheDocument();
  });

  it('says so when the summary fails', async () => {
    fetchTaskExportSummary.mockRejectedValue(new Error('boom'));
    renderBoardExport();

    expect(await screen.findByRole('alert')).toHaveTextContent("Couldn't prepare the export.");
  });

  it('from Settings: opens on the account backup, named after the app, with no board picker', async () => {
    exportAccount.mockResolvedValue(undefined);
    const onClose = vi.fn();
    render(<ExportDialog initialChoice="backup" onClose={onClose} />);

    expect(screen.getByRole('radio', { name: /Backlog\.fyi/ })).toBeChecked();
    expect(screen.queryByLabelText('Board')).not.toBeInTheDocument();
    expect(fetchTaskExportSummary).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'Download' }));
    await vi.waitFor(() => expect(onClose).toHaveBeenCalled());
    expect(exportAccount).toHaveBeenCalled();
  });

  it('keeps the dialog open and says so when the backup fails', async () => {
    exportAccount.mockRejectedValue(new Error('boom'));
    const onClose = vi.fn();
    render(<ExportDialog initialChoice="backup" onClose={onClose} />);

    fireEvent.click(screen.getByRole('button', { name: 'Download' }));
    expect(await screen.findByRole('alert')).toHaveTextContent("Couldn't export your data.");
    expect(onClose).not.toHaveBeenCalled();
  });

  it('switches from the backup to a board export on the default board', async () => {
    fetchTaskExportSummary.mockResolvedValue(summary);
    render(<ExportDialog initialChoice="backup" onClose={vi.fn()} />);

    fireEvent.click(screen.getByRole('radio', { name: /Todoist/ }));

    expect(await screen.findByText(/12 open tasks/)).toBeInTheDocument();
    expect(fetchTaskExportSummary).toHaveBeenCalledWith('board-0', 'todoist-csv');
  });
});
