import { defineConfig } from '@playwright/test';
if (process.env.TAXIDO_REAL_AUTOMATIC_E2E !== 'yes') throw new Error('AD03 requires an explicit opt-in and a fresh isolated fixture.');
process.env.PLAYWRIGHT_NO_COPY_PROMPT = '1';
export default defineConfig({
  testDir: './e2e-real', testMatch: 'automatic-dispatch.spec.ts', workers: 1, fullyParallel: false, timeout: 120_000,
  outputDir: './test-results-automatic-dispatch-real', reporter: [['list']],
  use: { baseURL: 'http://127.0.0.1:4191', browserName: 'chromium', channel: 'msedge', headless: true, trace: 'off', screenshot: 'off', video: 'off' },
  webServer: { command: 'node e2e-real/automatic-dispatch-server.mjs', url: 'http://127.0.0.1:4191', reuseExistingServer: false },
});
