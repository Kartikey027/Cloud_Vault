import { defineConfig, devices } from '@playwright/test';

const port = Number(process.env.E2E_PORT ?? 5173);
const baseURL = process.env.E2E_BASE_URL ?? `http://localhost:${port}`;

/**
 * End-to-end tests drive a real browser against the real API. The backend and its infrastructure
 * are started beforehand (see the README, "End-to-end tests"); the dev server is started here and
 * forwards `/api` to the backend, so the browser only ever talks to its own origin.
 */
export default defineConfig({
  testDir: './e2e',
  // Uploads of several megabytes and a page reload in the middle of one need more than the default.
  timeout: 120_000,
  expect: { timeout: 15_000 },
  // The tests share one backend and one object store; running them one after another keeps the
  // timing of uploads predictable.
  fullyParallel: false,
  workers: 1,
  forbidOnly: Boolean(process.env.CI),
  retries: process.env.CI ? 1 : 0,
  // In CI the GitHub reporter adds the result to the check run as an annotation.
  reporter: process.env.CI ? [['list'], ['github'], ['html', { open: 'never' }]] : [['list']],
  use: {
    baseURL,
    acceptDownloads: true,
    trace: 'retain-on-failure',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    command: `npm run dev -- --port ${port} --strictPort`,
    url: baseURL,
    reuseExistingServer: !process.env.CI,
    timeout: 120_000,
  },
});
