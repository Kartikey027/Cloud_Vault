import { useDocumentTitle } from '../../app/useDocumentTitle';

/** The root of the user's files. The file browser is built in Phase 11. */
export function DrivePage() {
  useDocumentTitle('My Drive');
  return (
    <section className="drive" aria-labelledby="drive-heading">
      <h1 id="drive-heading">My Drive</h1>
      <p className="drive__empty">Your files and folders will appear here.</p>
    </section>
  );
}
