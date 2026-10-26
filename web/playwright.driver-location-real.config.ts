import { defineConfig } from '@playwright/test';
if (process.env.TAXIDO_REAL_DRIVER_LOCATION_E2E !== 'yes') throw new Error('AD01 requires explicit opt-in and a fresh isolated fixture.');
process.env.PLAYWRIGHT_NO_COPY_PROMPT = '1';
export default defineConfig({
  testDir: './e2e-real', testMatch: 'driver-location.spec.ts', workers: 1, fullyParallel: false, timeout: 120_000,
  outputDir: './test-results-driver-location-real', reporter: [['list']],
  use: { baseURL: 'http://127.0.0.1:4190', browserName: 'chromium', channel: 'msedge', headless: true, trace: 'off', screenshot: 'off', video: 'off' },
  webServer: { command: 'node e2e-real/driver-location-server.mjs', url: 'http://127.0.0.1:4190', reuseExistingServer: false },
});
