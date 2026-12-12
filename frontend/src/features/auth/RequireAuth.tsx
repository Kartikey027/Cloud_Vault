import { Navigate, Outlet, useLocation } from 'react-router';
import { Spinner } from '../../components/Spinner';
import { ServiceUnavailable } from '../../pages/ServiceUnavailablePage';
import { useAuth } from './authContext';

/**
 * Renders the protected routes only while there is a session. Without one the user is sent to the
 * sign-in page, which returns them here after they sign in.
 */
export function RequireAuth() {
  const { status, error, retry } = useAuth();
  const location = useLocation();

  if (status === 'loading') {
    return <Spinner label="Loading your session…" />;
  }
  if (status === 'unavailable') {
    return <ServiceUnavailable error={error} onRetry={retry} />;
  }
  if (status === 'anonymous') {
    const redirect = `${location.pathname}${location.search}`;
    return <Navigate to={`/sign-in?redirect=${encodeURIComponent(redirect)}`} replace />;
  }
  return <Outlet />;
}
