import { loopbackBrowser } from "./tests/fixtures/loopback-browser";
import { defineConfig, devices } from "@playwright/test";
import { join } from "node:path";
if (!process.env.TAXIDO_NEXT_AUTH_PRIVATE || !process.env.TAXIDO_NEXT_AUTH_READY) throw new Error("Protected fixture paths required");
export default defineConfig({
  testDir: "./tests/security-live", workers: 1, fullyParallel: false, retries: 0, timeout: 60000,
  reporter: [["list"], ["json", { outputFile: join(process.env.TAXIDO_NEXT_AUTH_PRIVATE, "browser-results.json") }]],
  outputDir: join(process.env.TAXIDO_NEXT_AUTH_PRIVATE, "browser-artifacts"),
  use: { ...loopbackBrowser, ...devices["Desktop Chrome"], channel: "chrome", baseURL: "https://127.0.0.1:8443", ignoreHTTPSErrors: true,
    screenshot: "off", video: "off", trace: "off" },
});
