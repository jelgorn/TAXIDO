import { expect, test } from "@playwright/test";

test("the test browser cannot connect to external IP addresses", async ({ page }) => {
  await expect(page.goto("http://192.0.2.1:8080/")).rejects.toThrow("ERR_PROXY_CONNECTION_FAILED");
});
