import { test, expect, type Page } from "@playwright/test";
async function fixture(page: Page) {
  let logged = false;
  const calls: { path: string; body: unknown }[] = [];
  await page.addInitScript(() =>
    localStorage.setItem(
      "taxido.privacy-notice.v1",
      JSON.stringify({ version: 1, savedAt: Date.now() }),
    ),
  );
  await page.route("**/api/v1/**", async (route) => {
    const req = route.request(),
      path = new URL(req.url()).pathname;
    let body: unknown = null;
    if (req.postData()) body = req.postDataJSON();
    calls.push({ path, body });
    if (path.endsWith("/csrf"))
      return route.fulfill({
        json: {
          headerName: "X-XSRF-TOKEN",
          cookieName: "TAXIDO_DEV_XSRF_TOKEN",
        },
        headers: {
          "Set-Cookie":
            "TAXIDO_DEV_XSRF_TOKEN=fixture-csrf; Path=/; SameSite=Lax",
        },
      });
    if (req.method() === "POST") {
      expect(req.headers()["x-xsrf-token"]).toBe("fixture-csrf");
      expect(req.headers().authorization).toBeUndefined();
    }
    if (path.endsWith("/me"))
      return logged
        ? route.fulfill({
            json: {
              accountId: "11111111-1111-4111-8111-111111111111",
              email: "fixture@example.test",
              roles: ["CUSTOMER"],
            },
          })
        : route.fulfill({ status: 401, json: { code: "UNAUTHENTICATED" } });
    if (path.endsWith("/refresh"))
      return route.fulfill({ status: 401, json: { code: "INVALID_REFRESH" } });
    if (path.endsWith("/login") && !path.includes("/google/")) {
      const payload = body as { email: string; password: string };
      expect(Object.keys(payload).sort()).toEqual(["email", "password"]);
      if (payload.password === "wrong")
        return route.fulfill({
          status: 401,
          json: { code: "INVALID_CREDENTIALS" },
        });
      logged = true;
      return route.fulfill({ status: 204 });
    }
    if (path.endsWith("/logout")) {
      logged = false;
      return route.fulfill({ status: 204 });
    }
    if (
      path.endsWith("/register") ||
      path.endsWith("/resend") ||
      path.endsWith("/request")
    )
      return route.fulfill({ status: 202, json: { message: "Accepted" } });
    if (path.endsWith("/verify-email")) {
      expect(body).toEqual({ email: "fixture@example.test", code: "123456" });
      return route.fulfill({ status: 204 });
    }
    if (path.endsWith("/google"))
      return route.fulfill({ json: { enabled: false } });
    return route.fulfill({
      status: 501,
      json: { code: "UNIMPLEMENTED_FIXTURE" },
    });
  });
  return calls;
}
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
