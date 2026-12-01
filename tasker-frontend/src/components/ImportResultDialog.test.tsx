import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { TaskImportReport } from '../api';
import { ImportResultDialog } from './ImportResultDialog';

const report: TaskImportReport = {
  imported: true,
  format: 'todoist-csv',
  target: 'NEW_BOARD',
  boardId: 'board-1',
  boardName: 'Household',
  tasks: 5,
  duplicates: 0,
  tasksWithLeftovers: 2,
  truncatedTasks: 0,
  newCategories: [],
  newTags: [],
  duplicateTitles: [],
  leftoverTitles: [],
  truncatedTitles: [],
};

describe('ImportResultDialog (tasks from another app)', () => {
  afterEach(cleanup);

  it('names the board the tasks went to and offers to open it', () => {
    render(<ImportResultDialog result={{ kind: 'tasksImported', report }} onClose={vi.fn()} />);

    expect(screen.getByText('Imported 5 tasks into Household.')).toBeInTheDocument();
    expect(screen.getByText('2 tasks kept some details in their descriptions.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Open the board' })).toBeInTheDocument();
  });

  it('explains a file over the task cap with the cap in it', () => {
    render(<ImportResultDialog result={{ kind: 'taskImportError', category: 'TOO_MANY_TASKS' }} onClose={vi.fn()} />);

    expect(screen.getByText('Too many tasks')).toBeInTheDocument();
    expect(screen.getByText(/up to 2,000 tasks/)).toBeInTheDocument();
    expect(screen.queryByText('Contact support')).not.toBeInTheDocument();
  });

  it('shows the localized limit line as the body of a limit refusal', () => {
    render(
      <ImportResultDialog
        result={{ kind: 'taskImportError', category: 'LIMIT_REACHED', detail: 'This board has reached its limit of 50 tags.' }}
        onClose={vi.fn()}
      />,
    );

    expect(screen.getByText('Over a limit')).toBeInTheDocument();
    expect(screen.getByText('This board has reached its limit of 50 tags.')).toBeInTheDocument();
  });
});
