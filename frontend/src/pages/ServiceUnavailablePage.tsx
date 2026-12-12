import { Button } from '../components/Button';
import { useDocumentTitle } from '../app/useDocumentTitle';

export interface ServiceUnavailableProps {
  error: Error | null;
  onRetry: () => void;
}

/** Shown when the app cannot tell whether the user has a session. */
export function ServiceUnavailable({ error, onRetry }: ServiceUnavailableProps) {
  useDocumentTitle('CloudVault is unavailable');
  return (
    <main className="standalone" id="main">
      <h1>CloudVault is unavailable</h1>
      <p>{error?.message ?? 'The server could not be reached.'}</p>
      <Button onClick={onRetry}>Try again</Button>
    </main>
  );
}
