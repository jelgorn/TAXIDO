import { loopbackBrowser } from "./tests/fixtures/loopback-browser";
import { defineConfig, devices } from "@playwright/test";
import { join } from "node:path";
if (process.env.TAXIDO_FULL_APP_E2E !== "confirm-isolated-controlled-card-only" || !process.env.TAXIDO_NEXT_AUTH_PRIVATE || !process.env.TAXIDO_NEXT_AUTH_READY)
  throw new Error("Explicit isolated shared CARD fixture required");
export default defineConfig({
  testDir: "./tests/full-app-live", workers: 1, retries: 0, timeout: 240000,
  reporter: [["list"], ["json", { outputFile: join(process.env.TAXIDO_NEXT_AUTH_PRIVATE, "full-app-browser-results.json") }]],
  outputDir: join(process.env.TAXIDO_NEXT_AUTH_PRIVATE, "full-app-browser-artifacts"),
  use: { ...loopbackBrowser, ...devices["Desktop Chrome"], channel: "chrome", baseURL: "https://127.0.0.1:8443", ignoreHTTPSErrors: true,
    screenshot: "off", video: "off", trace: "off" },
});
