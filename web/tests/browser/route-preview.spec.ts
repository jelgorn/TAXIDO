import { test, expect } from "@playwright/test";
test("preview route keeps illustrative behavior and never requests Google runtime or config", async ({ page }) => {
  const calls: string[] = [];
  await page.route("**/*", route => { const url = new URL(route.request().url()); if (url.origin !== "http://127.0.0.1:3001" || url.pathname === "/map-config.json") { calls.push(url.origin + url.pathname); return route.abort(); } return route.continue(); });
  await page.goto("/jazda"); await expect(page.getByRole("combobox", { name: "Miesto vyzdvihnutia", exact: true })).toHaveValue("Hodžovo námestie");
  await expect(page.locator(".map-note")).toContainText("ukážková trasa"); expect(calls).toEqual([]);
});
