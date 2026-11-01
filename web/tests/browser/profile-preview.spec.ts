import { test, expect } from "@playwright/test";

test("preview account never calls Spring or presents settings as persisted", async ({ page }) => {
  const requests: string[] = [];
  page.on("request", (request) => { if (request.url().includes("/api/v1/")) requests.push(request.url()); });
  await page.goto("/ucet");
  await page.getByLabel("Meno", { exact: true }).fill("Preview"); await page.getByLabel("Priezvisko").fill("Example");
  await page.getByRole("button", { name: "Uložiť zmeny" }).click();
  await expect(page.locator(".status")).toContainText("Žiadne údaje sa neuložili na server");
  await page.getByRole("button", { name: "Nastavenia", exact: true }).click();
  await page.getByRole("button", { name: "Uložiť nastavenia" }).click();
  await expect(page.locator(".status")).toContainText("len v tomto náhľade"); expect(requests).toEqual([]);
});
