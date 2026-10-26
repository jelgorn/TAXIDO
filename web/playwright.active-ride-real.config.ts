import { defineConfig } from '@playwright/test';
if (process.env.TAXIDO_REAL_ACTIVE_RIDE_E2E !== 'yes') throw new Error('I18 requires TAXIDO_REAL_ACTIVE_RIDE_E2E=yes and a fresh isolated fixture.');
export default defineConfig({
  testDir: './e2e-real', testMatch: 'active-ride.spec.ts', workers: 1, fullyParallel: false, timeout: 120_000,
  outputDir: './test-results-active-ride-real', reporter: [['list']],
  use: { baseURL: 'http://127.0.0.1:4188', browserName: 'chromium', channel: 'msedge', headless: true, trace: 'off', screenshot: 'off', video: 'off' },
  webServer: { command: 'node e2e-real/active-ride-server.mjs', url: 'http://127.0.0.1:4188', reuseExistingServer: false },
});
