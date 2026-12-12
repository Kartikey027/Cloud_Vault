const DEFAULT_DESTINATION = '/drive';

/**
 * The page to return to after signing in. Only an in-app path is accepted, so a crafted
 * `redirect` cannot send the user to another site or back to the sign-in page.
 */
export function safeRedirect(value: string | null): string {
  if (!value || !value.startsWith('/') || value.startsWith('//') || value.startsWith('/\\')) {
    return DEFAULT_DESTINATION;
  }
  const path = value.split(/[?#]/, 1)[0];
  if (path === '/sign-in' || path === '/register') {
    return DEFAULT_DESTINATION;
  }
  return value;
}
