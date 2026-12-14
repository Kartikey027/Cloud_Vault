import '@testing-library/jest-dom/vitest';
import { cleanup } from '@testing-library/react';
import { afterEach } from 'vitest';

// Testing Library only registers its own cleanup when the test globals exist; these tests import
// everything from `vitest` explicitly.
afterEach(() => {
  cleanup();
});

// jsdom has no `<dialog>` methods. The app only needs a dialog to open and to close; the focus
// trap and the top layer are the browser's job.
function showModal(this: HTMLDialogElement): void {
  if (this.open) {
    throw new DOMException('The dialog is already open.', 'InvalidStateError');
  }
  this.open = true;
}

function closeDialog(this: HTMLDialogElement): void {
  if (this.open) {
    this.open = false;
    this.dispatchEvent(new Event('close'));
  }
}

const dialogPrototype = globalThis.HTMLDialogElement.prototype;
if (!dialogPrototype.showModal) {
  dialogPrototype.showModal = showModal;
  dialogPrototype.close = closeDialog;
}
