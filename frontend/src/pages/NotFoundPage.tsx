import { Link } from 'react-router';
import { useDocumentTitle } from '../app/useDocumentTitle';

export function NotFoundPage() {
  useDocumentTitle('Page not found');
  return (
    <main className="standalone" id="main">
      <h1>Page not found</h1>
      <p>The page you asked for does not exist.</p>
      <Link className="button button--primary" to="/drive">
        Go to My Drive
      </Link>
    </main>
  );
}
