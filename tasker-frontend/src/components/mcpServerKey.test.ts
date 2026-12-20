import { describe, expect, it } from 'vitest';
import { mcpServerKey } from './mcpServerKey';

describe('mcpServerKey', () => {
  it('slugs the instance name', () => {
    expect(mcpServerKey('Backlog.fyi')).toBe('backlog-fyi');
    expect(mcpServerKey('  My Tasks! ')).toBe('my-tasks');
  });

  it('falls back when nothing usable is left', () => {
    expect(mcpServerKey('משימות')).toBe('backlog');
  });
});
