import { afterEach, describe, expect, it } from 'vitest';
import { takeLinkedBoardId } from './boardLink';

describe('takeLinkedBoardId', () => {
  afterEach(() => window.history.replaceState(null, '', '/'));

  it('returns the linked board and drops it from the address', () => {
    window.history.replaceState(null, '', '/?board=b-1&x=2#top');

    expect(takeLinkedBoardId()).toBe('b-1');
    expect(window.location.pathname + window.location.search + window.location.hash).toBe('/?x=2#top');
  });

  it('returns null without a board parameter and leaves the address alone', () => {
    window.history.replaceState(null, '', '/settings?telegramLink=ok');

    expect(takeLinkedBoardId()).toBeNull();
    expect(window.location.search).toBe('?telegramLink=ok');
  });

  it('treats an empty parameter as no link', () => {
    window.history.replaceState(null, '', '/?board=');

    expect(takeLinkedBoardId()).toBeNull();
    expect(window.location.search).toBe('');
  });
});
