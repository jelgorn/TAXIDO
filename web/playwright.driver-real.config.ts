import { defineConfig } from '@playwright/test';
if (process.env.TAXIDO_REAL_DRIVER_E2E !== 'yes') throw new Error('I17 requires TAXIDO_REAL_DRIVER_E2E=yes and a fresh isolated fixture.');
export default defineConfig({
  testDir: './e2e-real', testMatch: 'driver.spec.ts', workers: 1, fullyParallel: false, timeout: 120_000,
  outputDir: './test-results-driver-real', reporter: [['list']],
  use: { baseURL: 'http://127.0.0.1:4187', browserName: 'chromium', channel: 'msedge', headless: true, trace: 'off', screenshot: 'off', video: 'off' },
  webServer: { command: 'node e2e-real/driver-server.mjs', url: 'http://127.0.0.1:4187', reuseExistingServer: false },
});
