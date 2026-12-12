import { Navigate, Outlet } from 'react-router';
import { Spinner } from '../../components/Spinner';
import { useAuth } from './authContext';

/** Renders the sign-in and registration pages only while there is no session. */
export function GuestOnly() {
  const { status } = useAuth();

  if (status === 'loading') {
    return <Spinner label="Loading your session…" />;
  }
  if (status === 'authenticated') {
    return <Navigate to="/drive" replace />;
  }
  return <Outlet />;
}
