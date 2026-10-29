import { defineConfig } from '@playwright/test';

export default defineConfig({
  testDir: './component-e2e',
  outputDir: './test-results/components',
  workers: 1,
  timeout: 60_000,
  reporter: 'list',
  use: { baseURL: 'http://127.0.0.1:4175', browserName: 'chromium', channel: 'msedge',
    headless: true, reducedMotion: 'reduce', trace: 'off', screenshot: 'off', video: 'off' },
  webServer: { command: 'node ./node_modules/vite/bin/vite.js --host 127.0.0.1 --port 4175 --strictPort',
    url: 'http://127.0.0.1:4175/fixtures/design-system.html', reuseExistingServer: false },
});
