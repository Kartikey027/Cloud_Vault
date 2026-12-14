import { useEffect } from 'react';

/** Sets the document title while the calling page is mounted. */
export function useDocumentTitle(title: string): void {
  useEffect(() => {
    document.title = `${title} · CloudVault`;
  }, [title]);
}
