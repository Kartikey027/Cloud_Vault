import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { RouterProvider, createMemoryRouter } from 'react-router';
import { createApiClient, type ApiClient } from '../api/client';
import { routes } from '../app/router';
import { AuthProvider } from '../features/auth/AuthProvider';
import { createFakeApi, type FakeApi } from './fakeApi';

export interface RenderAppOptions {
  initialEntries?: string[];
  api?: FakeApi;
}

export interface RenderedApp {
  api: FakeApi;
  client: ApiClient;
  router: ReturnType<typeof createMemoryRouter>;
  user: ReturnType<typeof userEvent.setup>;
}

/** Renders the whole app at a URL, wired to the fake API. */
export function renderApp({ initialEntries = ['/'], api = createFakeApi() }: RenderAppOptions = {}) {
  const client = createApiClient({ baseUrl: 'http://api.test', fetch: api.fetch, createXhr: api.createXhr });
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const router = createMemoryRouter(routes, { initialEntries });
  const user = userEvent.setup();
  const view = render(
    <QueryClientProvider client={queryClient}>
      <AuthProvider client={client}>
        <RouterProvider router={router} />
      </AuthProvider>
    </QueryClientProvider>,
  );
  return { ...view, api, client, router, user };
}
