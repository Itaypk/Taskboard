import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError, request } from './api';

function problem(status: number, body: Record<string, unknown>): Response {
    return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/problem+json' } });
}

async function failure(): Promise<ApiError> {
    try {
        await request('/api/v1/x', {}, { emitErrors: false });
    } catch (e) {
        return e as ApiError;
    }
    throw new Error('expected the request to fail');
}

describe('request error messages', () => {
    afterEach(() => vi.unstubAllGlobals());

    it('replaces a usage-limit detail with a localized line naming the limit', async () => {
        vi.stubGlobal('fetch', vi.fn().mockResolvedValue(
            problem(409, { detail: 'Limit reached: at most 5000 open tasks on one board', code: 'TASK_LIMIT_REACHED', limit: 5000 }),
        ));

        const error = await failure();

        expect(error).toBeInstanceOf(ApiError);
        expect(error.code).toBe('TASK_LIMIT_REACHED');
        expect(error.userMessage).toBe('That would go over the task limit (5,000). Delete or archive some tasks first.');
    });

    it('keeps the server detail for other codes', async () => {
        vi.stubGlobal('fetch', vi.fn().mockResolvedValue(problem(409, { detail: 'Nothing to plan', code: 'NO_PLANNABLE_TASKS' })));

        const error = await failure();

        expect(error.userMessage).toBe('Nothing to plan');
    });
});
