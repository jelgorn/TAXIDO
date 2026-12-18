import { test, expect } from "@playwright/test";
import { fixture } from "../fixtures/auth.ts";
test("opt-in Spring login, rejection, logout use verified cookie/CSRF contracts", async ({
  page,
}) => {
  const calls = await fixture(page);
  await page.goto("/prihlasenie");
  await expect(
    page.getByText("Prihlásenie zabezpečuje TAXIDO.", { exact: false }),
  ).toBeVisible();
  await page
    .getByRole("textbox", { name: "Emailová adresa" })
    .fill("fixture@example.test");
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("wrong");
  await page
    .getByRole("button", { name: "Prihlásiť sa", exact: false })
    .last()
    .click();
  await expect(page.locator(".auth-notice")).toContainText(
    "Prihlásenie sa nepodarilo",
  );
  await expect(page.locator("form .auth-notice + .auth-submit")).toBeVisible();
  await expect(page).toHaveURL(/prihlasenie$/);
  await page
    .getByRole("textbox", { name: "Heslo", exact: true })
    .fill("ValidPassword123!");
  await page
    .getByRole("button", { name: "Prihlásiť sa", exact: false })
    .last()
    .click();
  await expect(page).toHaveURL(/ucet$/);
  await page.getByRole("button", { name: "Odhlásenie", exact: true }).click();
  await page.getByRole("button", { name: "Odhlásiť sa" }).click();
  await expect(page).toHaveURL(/prihlasenie$/);
  expect(calls.filter((c) => c.path.endsWith("/logout"))).toHaveLength(1);
  expect(calls.filter((c) => c.path === "/api/v1/web/auth/login")).toHaveLength(
    2,
  );
});
test("opt-in registration verifies email without inventing a session, and unavailable Google stays unavailable", async ({
  page,
}) => {
  const calls = await fixture(page);
  await page.goto("/registracia");
  await expect(page.getByRole("textbox", { name: "Meno a priezvisko" })).toHaveCount(0);
  await page
    .getByRole("textbox", { name: "Emailová adresa" })
    .fill("fixture@example.test");
  await page
    .getByRole("textbox", { name: "Heslo", exact: true })
    .fill("ValidPassword123!");
  await page
    .getByRole("textbox", { name: "Potvrdenie hesla" })
    .fill("ValidPassword123!");
  await expect(page.locator(".auth-consent input")).toHaveCount(0);
  await page.getByRole("button", { name: "Vytvoriť účet" }).click();
  await expect(page).toHaveURL(/overenie-emailu$/);
  await page.getByRole("textbox", { name: "Overovací kód" }).fill("123456");
  await page.getByRole("button", { name: "Overiť účet" }).click();
  await expect(page).toHaveURL(/prihlasenie$/);
  expect(calls.filter((c) => c.path === "/api/v1/web/auth/login")).toHaveLength(
    0,
  );
  await page.getByRole("button", { name: "Google", exact: true }).click();
  await expect(page.locator(".auth-notice")).toContainText(
    "nie je na serveri nakonfigurované",
  );
});
