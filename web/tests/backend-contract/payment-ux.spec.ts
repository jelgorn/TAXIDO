import { expect } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
import { accept, fixture, selection } from "../fixtures/booking-create";
import { capture, forceDark, test, visualTime } from "../fixtures/visual";

const viewports = [[320, 640], [375, 667], [390, 844], [430, 844], [768, 900],
  [1024, 768], [1280, 900], [1440, 950], [1920, 1080]] as const;

for (const dark of [false, true]) {
  test(`checkout payment geometry and card interaction across nine widths in ${dark ? "dark" : "light"}`, async ({ page }) => {
    if (dark) await forceDark(page);
    const state = await fixture(page, () => visualTime);
    const requests: string[] = [];
    page.on("request", request => {
      const path = new URL(request.url()).pathname;
      if (/\/(ride-options|quotes|bookings|payment-intents|payments)\b/.test(path)) requests.push(path);
    });
    await page.setViewportSize({ width: 390, height: 844 });
    await accept(page);
    const radio = page.getByRole("radio", { name: "Platba kartou", exact: true });
    const label = page.locator(".payment-choice");
    const action = page.getByRole("button", { name: "Pokračovať k platbe", exact: true });
    await expect(radio).toBeChecked();
    await expect(page.getByRole("group", { name: "Spôsob platby" }).getByRole("radio")).toHaveCount(1);
    const logo = label.getByRole("img", { name: "GoPay", exact: true });
    await expect(logo).toHaveAttribute("src", "/assets/gopay-logo.svg");
    if (dark) await expect(logo).toHaveCSS("background-color", "rgb(255, 255, 255)");
    await expect(label.locator(".selection-dot")).toHaveText("✓");
    await expect(label.locator(".selection-dot")).toHaveCSS("background-color", "rgb(255, 210, 0)");
    await expect(label).toHaveCSS("background-color", dark ? "rgb(28, 28, 28)" : "rgb(255, 255, 255)");
    const border = await label.evaluate(element => getComputedStyle(element).borderColor);
    const size = await label.boundingBox();
    const before = [...requests];
    await label.hover();
    await expect(label).not.toHaveCSS("background-color", dark ? "rgb(28, 28, 28)" : "rgb(255, 255, 255)");
    await expect(label).toHaveCSS("border-color", border);
    await label.click({ position: { x: 8, y: 8 } });
    await expect(radio).toBeChecked();
    await action.focus();
    await page.keyboard.press("Shift+Tab");
    await expect(radio).toBeFocused();
    await expect(label).toHaveCSS("outline-width", "3px");
    await page.keyboard.press("Space");
    await expect(radio).toBeChecked();
    expect(await label.boundingBox()).toEqual(size);
    const measurements = [];
    for (const [width, height] of viewports) {
      await page.setViewportSize({ width, height });
      await page.evaluate(() => scrollTo(0, 0));
      const box = (await action.boundingBox())!;
      const viewport = (await page.locator(".checkout-layout").boundingBox())!;
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width);
      expect(box.height).toBeGreaterThanOrEqual(44);
      expect(box.y + box.height).toBeLessThanOrEqual(height);
      if (width < 768) expect(box.width).toBeCloseTo((await label.boundingBox())!.width, 0);
      const columns = await page.locator(".checkout-layout").evaluate(node => getComputedStyle(node).gridTemplateColumns.split(" ").length);
      expect(columns).toBe(width < 768 ? 1 : 2);
      measurements.push({ width, height, checkoutHeight: Math.round(viewport.height), actionBottom: Math.round(box.y + box.height) });
    }
    console.log("PAYMENT UX GEOMETRY", dark ? "dark" : "light", JSON.stringify(measurements));
    expect(requests).toEqual(before);
    expect(state.posts).toBe(0);
    expect((await new AxeBuilder({ page }).include(".checkout-layout").analyze()).violations).toEqual([]);
  });
}

test("@visual-payment short checkout and quote expiry require deliberate renewal", async ({ page }, info) => {
  await page.setViewportSize({ width: 320, height: 420 });
  await page.clock.install({ time: visualTime });
  let now = await page.evaluate(() => Date.now());
  const state = await fixture(page, () => now);
  state.control.quoteLifetime = 20_000;
  const requests: string[] = [];
  page.on("request", request => {
    const path = new URL(request.url()).pathname;
    if (path.endsWith("/ride-options") || path.endsWith("/quotes")) requests.push(path);
  });
  await accept(page);
  const action = page.getByRole("button", { name: "Pokračovať k platbe", exact: true });
  await expect(page.getByRole("timer")).toContainText("Ponuka platí ešte");
  await page.evaluate(() => scrollTo(0, 0));
  const actionBeforeFocus = (await action.boundingBox())!;
  console.log("PAYMENT UX SHORT", JSON.stringify({ width: 320, height: 420,
    actionBottom: Math.round(actionBeforeFocus.y + actionBeforeFocus.height),
    requiredScroll: Math.max(0, Math.ceil(actionBeforeFocus.y + actionBeforeFocus.height - 420)) }));
  await action.focus();
  await expect(action).toBeInViewport({ ratio: 1 });
  await capture(page, info, { id: "checkout-short", screen: "Checkout", state: "320 × 420 · payment action focused", fixture: "booking-create" });
  await page.clock.fastForward(21_000);
  await expect(page.getByRole("status").filter({ hasText: "Ponuka vypršala." })).toBeVisible();
  await expect(page.getByRole("timer")).toHaveCount(0);
  await expect(action).toHaveCount(0);
  expect(requests).toEqual(["/api/v1/public/ride-options", "/api/v1/quotes"]);
  const renew = page.getByRole("button", { name: "Overiť cenu znova", exact: true });
  await capture(page, info, { id: "checkout-expired", screen: "Checkout", state: "Quote expired · deliberate renewal", fixture: "booking-create" });
  now = await page.evaluate(() => Date.now());
  await renew.dblclick();
  await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toBeVisible();
  await expect(action).toHaveCount(0);
  expect(requests).toEqual(["/api/v1/public/ride-options", "/api/v1/quotes", "/api/v1/quotes"]);
  expect(state.posts).toBe(0);
});

for (const status of ["BOOKING_CREATED", "REJECTED"] as const) {
  test(`return restores the existing intent and shows server outcome ${status}`, async ({ page }) => {
    const state = await fixture(page, () => visualTime);
    state.intentStatus = "PENDING_AUTHORIZATION";
    state.gwUrl = "https://gw.sandbox.gopay.com/gw/v3/checkout?token=contract-test";
    await page.route(state.gwUrl, route => route.fulfill({ contentType: "text/html", body: "<title>Fixture GoPay</title>" }));
    await accept(page);
    await page.getByRole("button", { name: "Pokračovať k platbe", exact: true }).click();
    await expect(page).toHaveTitle("Fixture GoPay");
    await page.goBack();
    await expect(page.getByRole("link", { name: "Pokračovať v platbe", exact: true })).toBeVisible();
    expect(state.posts).toBe(1);
    state.intentStatus = status;
    state.created = status === "BOOKING_CREATED";
    state.gwUrl = null;
    await page.goto("/platba/navrat?id=ignored&state=FAKE");
    if (status === "BOOKING_CREATED") {
      await expect(page).toHaveURL(/\/moje-jazdy\/[0-9a-f-]{36}$/);
      await page.reload();
      await expect(page.getByRole("heading", { level: 1 })).toHaveText("Hľadáme vodiča");
    } else {
      await expect(page).toHaveURL(/\/jazda\/potvrdenie$/);
      await expect(page.getByText("Platba zamietnutá.", { exact: true })).toBeVisible();
      await expect(page.locator(".checkout-summary")).toContainText("Economy");
      await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toBeVisible();
    }
    expect(state.posts).toBe(1);
    expect(new Set(state.keys).size).toBe(1);
  });
}

test("return signs back in to the owned attempt and opens its order automatically", async ({ page }) => {
  const state = await fixture(page, () => visualTime);
  state.intentStatus = "PENDING_AUTHORIZATION";
  await accept(page);
  await page.getByRole("button", { name: "Pokračovať k platbe", exact: true }).click();
  await expect(page.getByRole("heading", { name: "Overujeme rezerváciu platby" })).toBeVisible();
  state.ownerExpired = true;
  state.control.refreshRejected = true;
  state.intentStatus = "BOOKING_CREATED";
  state.created = true;
  await page.goto("/platba/navrat");
  await page.getByRole("main").getByRole("button", { name: "Prihlásiť sa", exact: true }).click();
  await page.getByRole("textbox", { name: "Emailová adresa" }).fill("fixture@example.test");
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("FixturePassword123!");
  await page.locator(".auth-submit").click();
  await expect(page).toHaveURL(/\/moje-jazdy\/[0-9a-f-]{36}$/);
  await page.reload();
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("Hľadáme vodiča");
  expect(state.posts).toBe(1);
});

test("lost client draft and return without an owned record offer safe navigation only", async ({ page }) => {
  const state = await fixture(page, () => visualTime);
  await selection(page);
  await page.reload();
  await expect(page.getByRole("heading", { name: "Výber jazdy nie je platný" })).toBeVisible();
  for (const query of ["", "?id=not-an-id", "?id=55555555-5555-4555-8555-555555555555&state=PAID"]) {
    await page.goto("/platba/navrat" + query);
    await expect(page).toHaveURL(/\/jazda\/potvrdenie$/);
    await expect(page.getByRole("main").getByRole("link", { name: "Moje jazdy" })).toHaveAttribute("href", "/moje-jazdy");
  }
  expect(state.intentReads).toBe(0);
  expect(state.posts).toBe(0);
});
