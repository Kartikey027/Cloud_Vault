import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

/** Where the dev and preview servers send `/api` requests. */
const apiTarget = process.env.CLOUDVAULT_DEV_API_TARGET ?? 'http://localhost:8080';

/**
 * Extra hostnames the dev and preview servers answer to, as a comma-separated list; an entry that
 * starts with a dot also covers its subdomains. `localhost` and IP addresses are always allowed.
 */
const allowedHosts = (process.env.CLOUDVAULT_DEV_ALLOWED_HOSTS ?? '')
  .split(',')
  .map((host) => host.trim())
  .filter(Boolean);

// The browser only ever calls `/api/...` on its own origin; the server forwards it to the backend.
const proxy = {
  '/api': { target: apiTarget, changeOrigin: true },
};

export default defineConfig({
  plugins: [react()],
  server: { port: 5173, allowedHosts, proxy },
  preview: { port: 4173, allowedHosts, proxy },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    include: ['src/**/*.test.{ts,tsx}'],
    restoreMocks: true,
  },
});
