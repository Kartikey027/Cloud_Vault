import { useEffect, useId, useRef, type FormEvent, type ReactNode } from 'react';
import { Button } from './Button';

export interface DialogProps {
  title: string;
  description?: string;
  /** The label of the button that submits the form. Without one the dialog only has its cancel button. */
  submitLabel?: string;
  /** The label of the button that closes the dialog without submitting. */
  cancelLabel?: string;
  /** While a request is running the dialog cannot be closed and the form cannot be submitted again. */
  busy?: boolean;
  /** Keeps the submit button inactive, for a form that has nothing to submit yet. */
  submitDisabled?: boolean;
  /** A wider dialog, for one that lists things next to its form. */
  wide?: boolean;
  onSubmit: () => void;
  onClose: () => void;
  children?: ReactNode;
}

/**
 * A modal form. The browser's own `<dialog>` supplies the focus trap, the inert background and the
 * top layer; the first field takes the focus and Escape closes the dialog. When the dialog goes
 * away the focus returns to the control that opened it, so that the keyboard goes on from there.
 */
export function Dialog({
  title,
  description,
  submitLabel,
  cancelLabel = 'Cancel',
  busy = false,
  submitDisabled = false,
  wide = false,
  onSubmit,
  onClose,
  children,
}: DialogProps) {
  const ref = useRef<HTMLDialogElement>(null);
  const closing = useRef(false);
  const opener = useRef<HTMLElement | null>(null);
  const titleId = useId();
  const descriptionId = useId();

  // `showModal` opens the dialog in the top layer, makes the rest of the page inert and moves the
  // focus to the first control inside. It throws when the dialog is already open.
  useEffect(() => {
    const dialog = ref.current;
    opener.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    if (dialog && !dialog.open) {
      dialog.showModal();
    }
    return () => {
      dialog?.close();
      // The browser hands the focus back by itself only while the dialog is still in the page;
      // React removes it first, so it is done here. A control that no longer exists is skipped.
      const target = opener.current;
      if (target && target.isConnected) {
        target.focus();
      }
    };
  }, []);

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!busy) {
      onSubmit();
    }
  }

  function requestClose() {
    // One key press reaches both handlers below; the dialog is closed once.
    if (busy || closing.current) {
      return;
    }
    closing.current = true;
    onClose();
  }

  return (
    <dialog
      ref={ref}
      className={wide ? 'dialog dialog--wide' : 'dialog'}
      aria-labelledby={titleId}
      aria-describedby={description ? descriptionId : undefined}
      onCancel={(event) => {
        event.preventDefault();
        requestClose();
      }}
      onKeyDown={(event) => {
        if (event.key === 'Escape') {
          event.preventDefault();
          requestClose();
        }
      }}
    >
      <form className="dialog__form" onSubmit={handleSubmit} noValidate>
        <h2 className="dialog__title" id={titleId}>
          {title}
        </h2>
        {description && (
          <p className="dialog__description" id={descriptionId}>
            {description}
          </p>
        )}
        {children}
        <div className="dialog__actions">
          <Button variant="secondary" onClick={requestClose} disabled={busy}>
            {cancelLabel}
          </Button>
          {submitLabel && (
            <Button type="submit" loading={busy} disabled={submitDisabled}>
              {submitLabel}
            </Button>
          )}
        </div>
      </form>
    </dialog>
  );
}
