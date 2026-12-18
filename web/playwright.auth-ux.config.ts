import { loopbackBrowser } from "./tests/fixtures/loopback-browser";
import { defineConfig } from "@playwright/test";

// Start the existing Next server explicitly against AuthUxDeviceFixture before this gate.
export default defineConfig({
  testDir: "./tests/auth-ux",
  timeout: 90_000,
  workers: 1,
  retries: 0,
  outputDir: "../.cache/auth-ux-01/browser-private",
  use: { ...loopbackBrowser, channel: "chrome", screenshot: "off", video: "off", trace: "off" },
});
