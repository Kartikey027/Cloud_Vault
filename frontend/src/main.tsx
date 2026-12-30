import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { createApiClient } from './api/client';
import { ApiError } from './api/problem';
import { App } from './app/App';
import { createAppRouter } from './app/router';
import { AuthProvider } from './features/auth/AuthProvider';
import './styles/index.css';

const container = document.getElementById('root');
if (!container) {
  throw new Error('The #root element is missing from index.html.');
}

async function previewClient() {
  const { createFakeApi } = await import('./test/fakeApi');
  const { makeFolder, makeFile } = await import('./test/seed');
  const user = { email: 'preview@example.com', password: crypto.randomUUID(), displayName: 'Guest' };
  const local = createFakeApi([user], { usedBytes: 0, quotaBytes: 20971520, maxFileSize: 10485760 });
  await local.signIn(user.email, user.password);
  const folder = await makeFolder(local, user, 'Project notes');
  await makeFolder(local, user, 'Invoices');
  await makeFile(local, user, 'Welcome.txt', 'Try creating a folder or uploading a sample file. Refresh to start over.');
  await makeFile(local, user, 'Checklist.txt', 'Review the draft and share feedback.', folder);
  const banner = document.createElement('div');
  banner.textContent = 'Browser demo · Files and shares stay in this tab and reset on refresh. Use sample data only.';
  banner.style.cssText = 'background:#203353;color:white;padding:8px;text-align:center;font:14px system-ui';
  document.body.prepend(banner);
  return createApiClient({ baseUrl: 'http://api.test', fetch: local.fetch, createXhr: local.createXhr });
}

const api = import.meta.env.VITE_PREVIEW === 'true' ? await previewClient() : createApiClient({ baseUrl: import.meta.env.VITE_API_BASE_URL ?? '' });
const router = createAppRouter();

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 30_000,
      // A rejected request is the user's answer; only a server-side failure is worth repeating.
      retry: (failures, error) =>
        failures < 2 && !(error instanceof ApiError && error.status >= 400 && error.status < 500),
    },
  },
});

createRoot(container).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <AuthProvider client={api}>
        <App router={router} />
      </AuthProvider>
    </QueryClientProvider>
  </StrictMode>,
);
