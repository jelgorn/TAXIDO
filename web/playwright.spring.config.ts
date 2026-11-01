import { defineConfig, devices } from "@playwright/test";
/** Explicit contract fixture, not a live Spring/database integration test. */
export default defineConfig({
  testDir: "./tests/backend-contract",
  workers: 1,
  reporter: "list",
  use: {
    baseURL: "http://127.0.0.1:3001",
    channel: "chrome",
    ...devices["Desktop Chrome"],
    screenshot: "off",
    video: "off",
    trace: "off",
  },
});
