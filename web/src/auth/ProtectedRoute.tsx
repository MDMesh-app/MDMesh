import { Navigate, Outlet, useLocation } from 'react-router';
import { useAuth } from './AuthContext';
import { paths } from '../routes';

/**
 * Guards nested routes: unauthenticated access retains the return path (checked by auth/safeReturnPath) and a session
 * expiry notice when applicable. Explicit sign-out goes to plain /login for the next account. The pages are
 * keyed by the account: when another tab signs in as someone else they mount afresh, instead of showing what the
 * previous account loaded. A role refresh keeps the account, so its pages stay as they are.
 */
export function ProtectedRoute() {
  const { user, explicitlySignedOut, sessionExpired } = useAuth();
  const location = useLocation();

  if (!user) {
    const from = location.pathname + location.search + location.hash;
    const query = explicitlySignedOut || from === paths.overview ? '' : `?from=${encodeURIComponent(from)}`;
    return <Navigate to={`${paths.login}${query}`} replace state={{ sessionExpired }} />;
  }
  return <Outlet key={user.id} />;
}
