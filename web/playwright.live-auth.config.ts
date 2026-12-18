import { loopbackBrowser } from "./tests/fixtures/loopback-browser";
import { defineConfig, devices } from "@playwright/test";
import { join } from "node:path";
if (!process.env.TAXIDO_NEXT_AUTH_READY || !process.env.TAXIDO_NEXT_AUTH_PRIVATE) throw new Error("Protected fixture paths required");
export default defineConfig({
  testDir: "./tests/live-auth", workers: 1, fullyParallel: false, timeout: 60000,
  reporter: "list", outputDir: join(process.env.TAXIDO_NEXT_AUTH_PRIVATE, "browser-results"),
  use: { ...loopbackBrowser, ...devices["Desktop Chrome"], channel: "chrome", baseURL: "http://127.0.0.1:3002", screenshot: "off", video: "off", trace: "off" },
});
