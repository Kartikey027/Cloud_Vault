import { Link, isRouteErrorResponse, useRouteError } from 'react-router';
import { useDocumentTitle } from '../app/useDocumentTitle';

/** Shown when a route fails to render. */
export function RouteErrorPage() {
  const error = useRouteError();
  useDocumentTitle('Something went wrong');

  const detail = isRouteErrorResponse(error)
    ? `The server answered ${error.status} ${error.statusText}.`
    : 'An unexpected error occurred.';

  return (
    <main className="standalone" id="main">
      <h1>Something went wrong</h1>
      <p>{detail}</p>
      <Link className="button button--primary" to="/drive">
        Go to My Drive
      </Link>
    </main>
  );
}
