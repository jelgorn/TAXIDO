import { defineConfig, devices } from "@playwright/test";
/** Explicit contract fixture, not a live Spring/database integration test. */
export default defineConfig({
  testDir: "./tests/backend-contract",
  snapshotPathTemplate: "{testDir}/../visual-baselines/{platform}/{arg}{ext}",
  updateSnapshots: "none",
  workers: 1,
  reporter: "list",
  webServer: {
    command: "npm run start",
    url: "http://127.0.0.1:3001",
    reuseExistingServer: false,
    env: { NEXT_PUBLIC_BACKEND_ENABLED: "true", TAXIDO_BACKEND_ORIGIN: "http://127.0.0.1:8081" },
  },
  use: {
    baseURL: "http://127.0.0.1:3001",
    channel: "chrome",
    ...devices["Desktop Chrome"],
    launchOptions: { args: ["--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE localhost, EXCLUDE 127.0.0.1"] },
    screenshot: "off",
    video: "off",
    trace: "off",
  },
});
