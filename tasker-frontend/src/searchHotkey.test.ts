import { afterEach, describe, expect, it } from 'vitest';
import { isSearchHotkey } from './searchHotkey';

function press(init: KeyboardEventInit, target: Element = document.body): boolean {
  let result = false;
  const listener = (e: KeyboardEvent) => { result = isSearchHotkey(e); };
  window.addEventListener('keydown', listener);
  target.dispatchEvent(new KeyboardEvent('keydown', { bubbles: true, ...init }));
  window.removeEventListener('keydown', listener);
  return result;
}

describe('isSearchHotkey', () => {
  afterEach(() => { document.body.replaceChildren(); });

  it('takes / and Ctrl/Cmd+K, on any layout', () => {
    expect(press({ key: '/' })).toBe(true);
    expect(press({ key: '/', shiftKey: true })).toBe(true); // German
    expect(press({ key: 'k', code: 'KeyK', ctrlKey: true })).toBe(true);
    expect(press({ key: 'k', code: 'KeyK', metaKey: true })).toBe(true);
    expect(press({ key: 'ל', code: 'KeyK', ctrlKey: true })).toBe(true); // Hebrew
  });

  it('leaves other keys alone', () => {
    expect(press({ key: 'f', code: 'KeyF', ctrlKey: true })).toBe(false);
    expect(press({ key: '/', ctrlKey: true })).toBe(false);
    expect(press({ key: 'k', code: 'KeyK' })).toBe(false);
    expect(press({ key: 't', code: 'KeyK', ctrlKey: true })).toBe(false); // Dvorak's Ctrl+T
  });

  it('lets / be typed into a text field, where Ctrl+K still works', () => {
    const input = document.body.appendChild(document.createElement('input'));
    expect(press({ key: '/' }, input)).toBe(false);
    expect(press({ key: 'k', code: 'KeyK', ctrlKey: true }, input)).toBe(true);
  });
});
