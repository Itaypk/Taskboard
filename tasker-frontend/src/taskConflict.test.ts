import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from './api';
import { payloadOf, saveTaskEdit, sameEditableContent, TaskEditConflictError } from './taskConflict';
import type { Task } from './types';

const base: Task = {
  id: 't1',
  title: 'Pay rent',
  description: '- [ ] transfer',
  status: 'todo',
  categoryId: 'c1',
  tags: [{ id: 'g1', label: 'home', colorId: 'sage' }],
  sortKey: 'm',
  createdAt: '2026-09-01T00:00:00Z',
  version: 3,
};

const conflict = () => new Response(
  JSON.stringify({ status: 409, code: 'TASK_EDIT_CONFLICT', detail: 'changed elsewhere' }),
  { status: 409, headers: { 'Content-Type': 'application/problem+json' } },
);
const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } });

/** Answers each request in turn and records the bodies that were sent. */
function mockFetch(...responses: Response[]) {
  const sent: { method: string; body: unknown }[] = [];
  vi.stubGlobal('fetch', vi.fn(async (_url: string, init?: RequestInit) => {
    sent.push({ method: init?.method ?? 'GET', body: init?.body ? JSON.parse(init.body as string) : undefined });
    return responses.shift()!;
  }));
  return sent;
}

describe('sameEditableContent', () => {
  it('ignores what a full replace cannot overwrite', () => {
    expect(sameEditableContent(base, { ...base, sortKey: 'z', assigneeUserId: 'u2', lastScheduledInSessionId: 's', version: 9 })).toBe(true);
  });

  it('notices an edit, a tag change and a rolled recurrence', () => {
    expect(sameEditableContent(base, { ...base, description: '- [x] transfer' })).toBe(false);
    expect(sameEditableContent(base, { ...base, tags: [] })).toBe(false);
    expect(sameEditableContent(base, { ...base, relevantFrom: '2026-10-25' })).toBe(false);
  });

  it('treats a blank and a missing value alike', () => {
    expect(sameEditableContent({ ...base, url: undefined }, { ...base, url: '' })).toBe(true);
  });
});

describe('saveTaskEdit', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('sends the base version', async () => {
    const sent = mockFetch(json({ ...base, status: 'done', version: 4 }));
    const saved = await saveTaskEdit('b1', base, from => ({ ...payloadOf(from), status: 'done' }), 'reapply');
    expect(saved.version).toBe(4);
    expect(sent).toHaveLength(1);
    expect(sent[0].body).toMatchObject({ status: 'done', version: 3 });
  });

  it('redoes a one-field action on the latest copy', async () => {
    const latest = { ...base, title: 'Pay the rent', version: 5 };
    const sent = mockFetch(conflict(), json(latest), json({ ...latest, status: 'done', version: 6 }));
    await saveTaskEdit('b1', base, from => ({ ...payloadOf(from), status: 'done' }), 'reapply');
    expect(sent.map(s => s.method)).toEqual(['PUT', 'GET', 'PUT']);
    // The other person's title survives; only the status flip is ours.
    expect(sent[2].body).toMatchObject({ title: 'Pay the rent', status: 'done', version: 5 });
  });

  it('retries an edit quietly when only invisible fields moved', async () => {
    const latest = { ...base, sortKey: 'a', version: 4 };
    const sent = mockFetch(conflict(), json(latest), json({ ...latest, title: 'Mine', version: 5 }));
    await saveTaskEdit('b1', base, () => ({ ...payloadOf(base), title: 'Mine' }), 'ask');
    expect(sent[2].body).toMatchObject({ title: 'Mine', version: 4 });
  });

  it('hands a real conflict back with the latest copy and saves nothing', async () => {
    const latest = { ...base, description: 'rewritten', version: 4 };
    const sent = mockFetch(conflict(), json(latest));
    const result = saveTaskEdit('b1', base, () => ({ ...payloadOf(base), title: 'Mine' }), 'ask');
    await expect(result).rejects.toBeInstanceOf(TaskEditConflictError);
    await expect(result).rejects.toMatchObject({ latest });
    expect(sent.map(s => s.method)).toEqual(['PUT', 'GET']);
  });

  it('passes other failures through', async () => {
    mockFetch(new Response('{}', { status: 500 }));
    await expect(saveTaskEdit('b1', base, payloadOf, 'reapply', { emitErrors: false })).rejects.toBeInstanceOf(ApiError);
  });
});
