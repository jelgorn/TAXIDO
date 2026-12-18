import { loopbackBrowser } from "./tests/fixtures/loopback-browser";
import { defineConfig, devices } from "@playwright/test";
export default defineConfig({
  testDir: "./tests/browser",
  fullyParallel: true,
  workers: 2,
  reporter: "list",
  use: {
    baseURL: "http://127.0.0.1:3001",
    channel: "chrome",
    ...loopbackBrowser,
    screenshot: "off",
    video: "off",
    trace: "off",
  },
  projects: [{ name: "chromium", use: { ...devices["Desktop Chrome"] } }],
  webServer: {
    command: "npm run dev",
    url: "http://127.0.0.1:3001",
    reuseExistingServer: false,
    env: { NEXT_PUBLIC_BACKEND_ENABLED: "false", TAXIDO_WEB_PREVIEW: "true", TAXIDO_LOCAL_GOOGLE_MAPS: "false" },
  },
});
