import { describe, expect, it } from 'vitest';
import { snapshotLabel } from './useOfflineNotice';

describe('snapshotLabel', () => {
    const now = new Date(2026, 11, 7, 15, 0).getTime();

    it('shows only the time for a copy taken today', () => {
        const label = snapshotLabel(new Date(2026, 11, 7, 9, 5).getTime(), now);
        expect(label).toMatch(/9:05/);
        expect(label).not.toMatch(/Dec/);
    });

    it('adds the day for an older copy', () => {
        expect(snapshotLabel(new Date(2026, 11, 5, 9, 5).getTime(), now)).toMatch(/Dec/);
    });
});
