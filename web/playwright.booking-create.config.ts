import { loopbackBrowser } from "./tests/fixtures/loopback-browser";
import { defineConfig, devices } from "@playwright/test";
import { join } from "node:path";
if (!process.env.TAXIDO_NEXT_AUTH_PRIVATE || !process.env.TAXIDO_NEXT_AUTH_READY) throw new Error("Protected isolated fixture paths required");
export default defineConfig({
  testDir: "./tests/booking-create-live", workers: 1, fullyParallel: false, timeout: 60000, reporter: "list",
  outputDir: join(process.env.TAXIDO_NEXT_AUTH_PRIVATE, "booking-create-browser-results"),
  use: { ...loopbackBrowser, ...devices["Desktop Chrome"], channel: "chrome", baseURL: "https://127.0.0.1:8443", ignoreHTTPSErrors: true,
    screenshot: "off", video: "off", trace: "off" },
});
