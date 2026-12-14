import { Link, Outlet } from 'react-router';

/** The centred card that holds the sign-in and registration pages. */
export function AuthLayout() {
  return (
    <div className="auth">
      <main className="auth__card" id="main">
        <Link className="auth__brand" to="/">
          CloudVault
        </Link>
        <Outlet />
      </main>
    </div>
  );
}
