import { defineConfig } from '@playwright/test';

if (process.env.TAXIDO_REAL_DISPATCH_E2E !== 'yes') throw new Error('I16 requires explicit TAXIDO_REAL_DISPATCH_E2E=yes and its disposable fixture.');
export default defineConfig({
  testDir: './e2e-real', testMatch: 'dispatch.spec.ts', workers: 1, fullyParallel: false, timeout: 120_000,
  outputDir: './test-results-real', reporter: [['list']],
  use: { baseURL: 'http://127.0.0.1:4186', browserName: 'chromium', channel: 'msedge', headless: true, trace: 'off', screenshot: 'off', video: 'off' },
  webServer: { command: 'node e2e-real/dispatch-server.mjs', url: 'http://127.0.0.1:4186', reuseExistingServer: false },
});
