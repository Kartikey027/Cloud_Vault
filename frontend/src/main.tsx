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

const api = createApiClient({ baseUrl: import.meta.env.VITE_API_BASE_URL ?? '' });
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
