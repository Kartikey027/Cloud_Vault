import { useState } from 'react';
import { Link, NavLink, Outlet } from 'react-router';
import { Alert } from '../../components/Alert';
import { Button } from '../../components/Button';
import { StorageUsage } from '../../components/StorageUsage';
import { asApiError } from '../../api/problem';
import { useAuth } from '../../features/auth/authContext';
import { UploadPanel } from '../../features/uploads/UploadPanel';
import { UploadProvider } from '../../features/uploads/UploadProvider';

/** The header of the signed-in app: navigation, storage usage and the account. */
export function AppLayout() {
  const { user, signOut } = useAuth();
  const [signingOut, setSigningOut] = useState(false);
  const [failure, setFailure] = useState<Error | null>(null);

  async function handleSignOut() {
    setSigningOut(true);
    setFailure(null);
    try {
      await signOut();
    } catch (error) {
      // The session stays, because the server still has it.
      setFailure(asApiError(error));
      setSigningOut(false);
    }
  }

  return (
    <div className="app">
      <a className="skip-link" href="#main">
        Skip to main content
      </a>
      <header className="app__header">
        <Link className="app__brand" to="/drive">
          CloudVault
        </Link>
        <nav className="app__nav" aria-label="Main">
          <NavLink
            to="/drive"
            className={({ isActive }) => (isActive ? 'app__nav-link app__nav-link--active' : 'app__nav-link')}
          >
            My Drive
          </NavLink>
          <NavLink
            to="/activity"
            className={({ isActive }) => (isActive ? 'app__nav-link app__nav-link--active' : 'app__nav-link')}
          >
            Activity
          </NavLink>
        </nav>
        {user && (
          <div className="app__account">
            <StorageUsage quota={user.quota} />
            <span className="app__user">{user.displayName ?? user.email}</span>
            <Button variant="secondary" onClick={handleSignOut} loading={signingOut}>
              Sign out
            </Button>
          </div>
        )}
      </header>
      {failure && (
        <div className="app__notice">
          <Alert tone="error" title="Could not sign out">
            {failure.message}
          </Alert>
        </div>
      )}
      <main className="app__main" id="main" tabIndex={-1}>
        <UploadProvider>
          <Outlet />
          <UploadPanel />
        </UploadProvider>
      </main>
    </div>
  );
}
