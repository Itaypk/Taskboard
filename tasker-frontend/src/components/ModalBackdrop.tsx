import { useRef, type MouseEvent, type ReactNode } from 'react';

interface ModalBackdropProps {
  className: string;
  onDismiss: () => void;
  children?: ReactNode;
}

/**
 * The area around a dialog; clicking it dismisses the dialog.
 *
 * Only a press that both starts and ends on the backdrop counts. When a drag crosses the dialog's
 * edge (selecting a text field's contents with a wide movement), the browser still fires `click`,
 * on the closest common ancestor, which is this element. The click alone can't tell the two apart.
 */
export function ModalBackdrop({ className, onDismiss, children }: ModalBackdropProps) {
  const pressStartedHere = useRef(false);
  const pressEndedHere = useRef(false);

  const isOnBackdrop = (e: MouseEvent) => e.target === e.currentTarget;

  return (
    <div
      className={className}
      onMouseDown={e => { pressStartedHere.current = isOnBackdrop(e); }}
      onMouseUp={e => { pressEndedHere.current = isOnBackdrop(e); }}
      onClick={e => {
        if (isOnBackdrop(e) && pressStartedHere.current && pressEndedHere.current) onDismiss();
      }}
    >
      {children}
    </div>
  );
}
