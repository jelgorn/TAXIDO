import { defineConfig } from '@playwright/test';

export default defineConfig({
  testDir: './e2e-real', testMatch: 'my-rides.spec.ts', workers: 1, fullyParallel: false, timeout: 120_000,
  outputDir: './test-results-real', reporter: [['list']],
  use: { baseURL: 'http://127.0.0.1:4174', browserName: 'chromium', channel: 'msedge', headless: true, trace: 'off', screenshot: 'off', video: 'off' },
  webServer: { command: 'node e2e-real/quote-server.mjs', url: 'http://127.0.0.1:4174', reuseExistingServer: false },
});
