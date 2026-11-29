import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { HolidayRegions } from './HolidayRegions';

const { fetchHolidayRegions, updateHolidayRegions } = vi.hoisted(() => ({
  fetchHolidayRegions: vi.fn(),
  updateHolidayRegions: vi.fn(),
}));

vi.mock('../api', async () => {
  const actual = await vi.importActual<typeof import('../api')>('../api');
  return { ...actual, fetchHolidayRegions, updateHolidayRegions };
});

const available = ['DE', 'FR', 'IL', 'US'];

describe('HolidayRegions', () => {
  beforeEach(() => vi.clearAllMocks());
  afterEach(cleanup);

  it('suggests the time zone region without turning it on, and adds it on click', async () => {
    fetchHolidayRegions.mockResolvedValue({ regions: [], available, suggested: 'IL' });
    updateHolidayRegions.mockResolvedValue({ regions: ['IL'], available, suggested: 'IL' });
    render(<HolidayRegions />);

    fireEvent.click(await screen.findByRole('button', { name: 'Add Israel?' }));

    expect(updateHolidayRegions).toHaveBeenCalledWith(['IL']);
    expect(await screen.findByRole('button', { name: 'Remove Israel' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Add Israel?' })).not.toBeInTheDocument();
  });

  it('adds from the list, which leaves out regions already picked, and removes', async () => {
    fetchHolidayRegions.mockResolvedValue({ regions: ['IL'], available, suggested: 'IL' });
    updateHolidayRegions.mockResolvedValue({ regions: ['IL', 'FR'], available, suggested: 'IL' });
    render(<HolidayRegions />);

    const picker = await screen.findByRole('combobox', { name: 'Add a country…' });
    expect(screen.queryByRole('option', { name: 'Israel' })).not.toBeInTheDocument();
    fireEvent.change(picker, { target: { value: 'FR' } });
    expect(updateHolidayRegions).toHaveBeenLastCalledWith(['IL', 'FR']);

    updateHolidayRegions.mockResolvedValue({ regions: ['FR'], available, suggested: 'IL' });
    fireEvent.click(await screen.findByRole('button', { name: 'Remove Israel' }));
    expect(updateHolidayRegions).toHaveBeenLastCalledWith(['FR']);
  });

  it('hides the list at three regions', async () => {
    fetchHolidayRegions.mockResolvedValue({ regions: ['DE', 'FR', 'IL'], available, suggested: null });
    render(<HolidayRegions />);

    expect(await screen.findByText('Up to 3 countries.')).toBeInTheDocument();
    expect(screen.queryByRole('combobox')).not.toBeInTheDocument();
  });
});
