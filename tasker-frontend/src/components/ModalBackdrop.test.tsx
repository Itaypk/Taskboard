import { fireEvent, render, screen } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import { ModalBackdrop } from './ModalBackdrop';

function setUp() {
  const onDismiss = vi.fn();
  const { container } = render(
    <ModalBackdrop className="modal-overlay" onDismiss={onDismiss}>
      <input aria-label="name" />
    </ModalBackdrop>,
  );
  return { onDismiss, backdrop: container.firstElementChild!, input: screen.getByLabelText('name') };
}

/** Browsers send the click to the closest common ancestor of where the press started and ended. */
function press(from: Element, to: Element, clickTarget: Element) {
  fireEvent.mouseDown(from);
  fireEvent.mouseUp(to);
  fireEvent.click(clickTarget);
}

it('dismisses on a click on the backdrop', () => {
  const { onDismiss, backdrop } = setUp();
  press(backdrop, backdrop, backdrop);
  expect(onDismiss).toHaveBeenCalledOnce();
});

it('ignores a click inside the dialog', () => {
  const { onDismiss, input } = setUp();
  press(input, input, input);
  expect(onDismiss).not.toHaveBeenCalled();
});

it('ignores a drag that crosses the edge of the dialog, in either direction', () => {
  const { onDismiss, backdrop, input } = setUp();
  press(input, backdrop, backdrop);
  press(backdrop, input, backdrop);
  expect(onDismiss).not.toHaveBeenCalled();
});
