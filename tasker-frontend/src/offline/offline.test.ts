import { afterEach, describe, expect, it } from 'vitest';
import { getOfflineStatus, noteNetworkFailure, noteResponse, resetOfflineStatus, SNAPSHOT_HEADER } from './offline';

const live = () => new Response('[]', { status: 200 });
const snapshot = (at: number) => new Response('[]', { status: 200, headers: { [SNAPSHOT_HEADER]: String(at) } });

describe('offline status', () => {
    afterEach(resetOfflineStatus);

    it('starts online and stays online on live responses', () => {
        noteResponse(live());
        expect(getOfflineStatus()).toEqual({ offline: false });
    });

    it('goes offline on a snapshot, reporting the oldest one served', () => {
        noteResponse(snapshot(2_000));
        noteResponse(snapshot(1_000));
        noteResponse(snapshot(3_000));
        expect(getOfflineStatus()).toEqual({ offline: true, snapshotAt: 1_000 });
    });

    it('goes offline without a time on a network failure, and keeps a snapshot time it already has', () => {
        noteNetworkFailure();
        expect(getOfflineStatus()).toEqual({ offline: true, snapshotAt: null });
        noteResponse(snapshot(5_000));
        noteNetworkFailure();
        expect(getOfflineStatus()).toEqual({ offline: true, snapshotAt: 5_000 });
    });

    it('comes back online on the first live response, error statuses included', () => {
        noteResponse(snapshot(1_000));
        noteResponse(new Response(null, { status: 500 }));
        expect(getOfflineStatus()).toEqual({ offline: false });
    });
});
