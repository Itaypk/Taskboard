import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { TaskExportSummary } from '../api';
import { TaskExportDialog } from './TaskExportDialog';

const { fetchTaskExportSummary } = vi.hoisted(() => ({ fetchTaskExportSummary: vi.fn() }));

vi.mock('../api', async () => {
  const actual = await vi.importActual<typeof import('../api')>('../api');
  return { ...actual, fetchTaskExportSummary };
});

const summary: TaskExportSummary = {
  format: 'todoist-csv',
  fileName: 'Household.csv',
  tasks: 12,
  warnings: [
    { code: 'CLOSED_TASKS_LEFT_OUT', count: 3, examples: ['Fix the gate'] },
    { code: 'TAGS_RENAMED', count: 1, examples: ['waiting for'] },
  ],
};

function renderDialog() {
  const onClose = vi.fn();
  render(<TaskExportDialog boardId="board-1" format="todoist-csv" onClose={onClose} />);
  return onClose;
}

describe('TaskExportDialog', () => {
  beforeEach(() => vi.clearAllMocks());
  afterEach(cleanup);

  it('shows what the file holds and what Todoist changes, and links the download', async () => {
    fetchTaskExportSummary.mockResolvedValue(summary);
    const onClose = renderDialog();

    expect(await screen.findByText(/12 open tasks will go into Household\.csv/)).toBeInTheDocument();
    expect(fetchTaskExportSummary).toHaveBeenCalledWith('board-1', 'todoist-csv');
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

  it('offers no download for a board without open tasks', async () => {
    fetchTaskExportSummary.mockResolvedValue({ ...summary, tasks: 0, warnings: [] });
    renderDialog();

    expect(await screen.findByText('This board has no open tasks to export.')).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'Download' })).not.toBeInTheDocument();
  });

  it('says so when the summary fails', async () => {
    fetchTaskExportSummary.mockRejectedValue(new Error('boom'));
    renderDialog();

    expect(await screen.findByRole('alert')).toHaveTextContent("Couldn't prepare the export.");
  });
});
