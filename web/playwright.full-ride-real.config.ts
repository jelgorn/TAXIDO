import { defineConfig } from '@playwright/test';
if (process.env.TAXIDO_REAL_FULL_RIDE_E2E !== 'yes') throw new Error('I19 requires TAXIDO_REAL_FULL_RIDE_E2E=yes and a fresh isolated fixture.');
// Verified in the locked Playwright runtime: suppress automatic DOM snapshots containing form/contact values.
process.env.PLAYWRIGHT_NO_COPY_PROMPT = '1';
export default defineConfig({
  testDir: './e2e-real', testMatch: 'full-ride.spec.ts', workers: 1, fullyParallel: false, timeout: 180_000,
  outputDir: './test-results-full-ride-real', reporter: [['list']],
  use: { baseURL: 'http://127.0.0.1:4189', browserName: 'chromium', channel: 'msedge', headless: true, trace: 'off', screenshot: 'off', video: 'off' },
  webServer: { command: 'node e2e-real/full-ride-server.mjs', url: 'http://127.0.0.1:4189', reuseExistingServer: false },
});
