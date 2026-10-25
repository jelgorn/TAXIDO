import { defineConfig } from '@playwright/test';

const origin = process.env.TAXIDO_REAL_E2E_ORIGIN ?? 'http://127.0.0.1:5173';
if (!['127.0.0.1', 'localhost', '[::1]'].includes(new URL(origin).hostname)) throw new Error('Real auth E2E requires an isolated loopback backend.');

export default defineConfig({
  outputDir: './test-results-real',
  testDir: './e2e-real', workers: 1, fullyParallel: false, timeout: 60_000,
  reporter: [['list']],
  use: { baseURL: origin, browserName: 'chromium', channel: 'msedge', headless: true,
    ignoreHTTPSErrors: true, trace: 'off', screenshot: 'off', video: 'off' },
});
