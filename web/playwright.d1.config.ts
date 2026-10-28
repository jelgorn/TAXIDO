import { defineConfig } from '@playwright/test';
if (process.env.TAXIDO_D1_TECH !== 'yes') throw new Error('D1 requires an explicit isolated fixture opt-in');
process.env.PLAYWRIGHT_NO_COPY_PROMPT = '1';
export default defineConfig({
  testDir: './e2e-real', testMatch: 'd1.spec.ts', workers: 1, timeout: 300_000,
  outputDir: '../.cache/d1/browser-output', reporter: [['list'], ['json', { outputFile: '../.cache/d1/browser-results.json' }]],
  use: { baseURL: 'http://127.0.0.1:4192', browserName: 'chromium', channel: 'msedge', headless: true, trace: 'off', screenshot: 'off', video: 'off' },
  webServer: { command: 'node e2e-real/d1-server.mjs', url: 'http://127.0.0.1:4192', reuseExistingServer: false },
});
