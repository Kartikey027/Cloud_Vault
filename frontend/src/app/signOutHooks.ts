/**
 * Work that has to run when the user signs out, before the local session ends: an upload manager
 * stops its transfers so that nothing is sent with a session that is being closed. A hook that
 * fails does not keep the user signed in.
 */
type SignOutHook = () => Promise<void> | void;

const hooks = new Set<SignOutHook>();

/** Registers work to run before the session ends. Returns the function that unregisters it. */
export function onSignOut(hook: SignOutHook): () => void {
  hooks.add(hook);
  return () => {
    hooks.delete(hook);
  };
}

export async function runSignOutHooks(): Promise<void> {
  const pending = [...hooks].map(async (hook) => {
    try {
      await hook();
    } catch {
      // The session ends either way.
    }
  });
  await Promise.all(pending);
}
