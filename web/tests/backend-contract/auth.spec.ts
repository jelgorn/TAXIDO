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
test("opt-in registration proves the email before asking for a password, survives a reload and signs in", async ({
  page,
}) => {
  const calls = await fixture(page);
  await page.goto("/registracia");
  await expect(page.getByRole("textbox", { name: "Heslo", exact: true })).toHaveCount(0);
  await page.getByRole("textbox", { name: "Emailová adresa" }).fill("fixture@example.test");
  await page.getByRole("button", { name: "Google", exact: true }).click();
  await expect(page.locator(".auth-notice")).toContainText("nie je na serveri nakonfigurované");
  await page.getByRole("button", { name: "Poslať overovací kód" }).click();
  await expect(page).toHaveURL(/overenie-emailu$/);
  await expect(page.locator(".auth-heading")).toContainText("účet s touto adresou už existuje");
  await page.getByRole("textbox", { name: "Overovací kód" }).fill("654321");
  await page.getByRole("button", { name: "Overiť email" }).click();
  await expect(page.locator(".auth-notice")).toContainText("Kód je nesprávny");
  await page.reload();
  await expect(page.getByRole("textbox", { name: "Emailová adresa" })).toHaveValue("fixture@example.test");
  await page.getByRole("textbox", { name: "Overovací kód" }).fill("123456");
  await page.getByRole("button", { name: "Overiť email" }).click();
  await expect(page.getByRole("heading", { name: "Nastavte si heslo." })).toBeVisible();
  await page.reload();
  await expect(page.getByRole("textbox", { name: "Meno a priezvisko" })).toHaveCount(0);
  await expect(page.locator(".auth-consent input")).toHaveCount(0);
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("ValidPassword123!");
  await page.getByRole("textbox", { name: "Potvrdenie hesla" }).fill("ValidPassword123!");
  await page.getByRole("button", { name: "Vytvoriť účet" }).click();
  await expect(page).toHaveURL(/ucet$/);
  expect(await page.evaluate(() => sessionStorage.getItem("taxido.registration.v1"))).toBeNull();
  expect(calls.filter((c) => c.path.includes("/registration")).map((c) => c.path)).toEqual([
    "/api/v1/auth/registration", "/api/v1/auth/registration/verify", "/api/v1/auth/registration/verify", "/api/v1/web/auth/registration/complete",
  ]);
  expect(calls.filter((c) => c.path === "/api/v1/web/auth/login")).toHaveLength(0);
});
test("registration whose right to finish ran out returns to the code, an existing account to sign-in", async ({ page }) => {
  await fixture(page);
  let code = "INVALID_REGISTRATION", status = 400;
  await page.route("**/registration/complete", (route) => route.fulfill({ status, json: { code } }));
  await page.goto("/overenie-emailu");
  await page.getByRole("button", { name: "Začať registráciu" }).click();
  await page.getByRole("textbox", { name: "Emailová adresa" }).fill("fixture@example.test");
  await page.getByRole("button", { name: "Poslať overovací kód" }).click();
  for (const next of ["Inak si vyžiadajte nový kód.", "už máte účet"]) {
    await page.getByRole("textbox", { name: "Overovací kód" }).fill("123456");
    await page.getByRole("button", { name: "Overiť email" }).click();
    await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("ValidPassword123!");
    await page.getByRole("textbox", { name: "Potvrdenie hesla" }).fill("ValidPassword123!");
    await page.getByRole("button", { name: "Vytvoriť účet" }).click();
    await expect(page.locator(".auth-notice")).toContainText(next);
    if (code === "EMAIL_ALREADY_REGISTERED") break;
    [code, status] = ["EMAIL_ALREADY_REGISTERED", 409];
  }
  await page.getByRole("button", { name: "Späť na prihlásenie" }).click();
  await expect(page).toHaveURL(/prihlasenie$/);
});
