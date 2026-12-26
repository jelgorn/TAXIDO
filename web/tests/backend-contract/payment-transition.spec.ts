import { expect } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
import { RECOVERY_KEY } from "../../src/features/booking/recovery";
import { accept, fixture } from "../fixtures/booking-create";
import { trackingProvider } from "../fixtures/booking-detail";
import { bookingFixture } from "../fixtures/booking";
import { capture, forceDark, test, visualTime } from "../fixtures/visual";

test.use({ reducedMotion: "reduce" });

const finalReview = process.env.TAXIDO_PAYMENT_FINAL_CAPTURE === "1";
const checkoutAction = "Pokračovať k platbe";
const waiting = "Overujeme rezerváciu platby";
const order = /\/moje-jazdy\/[0-9a-f-]{36}$/;

for (const width of [320, 390, 768, 1440]) for (const dark of [false, true]) {
  test(`@visual-payment-transition automatic flow at ${width} ${dark ? "dark" : "light"}`, async ({ page }, info) => {
    await page.setViewportSize({ width, height: width < 768 ? 844 : 950 });
    await page.clock.install({ time: visualTime });
    if (dark) await forceDark(page);
    const state = await fixture(page, () => visualTime);
    state.intentStatus = "PENDING_AUTHORIZATION";
    let release!: () => void;
    const sending = new Promise<void>(resolve => { release = resolve; });
    await page.route("**/api/v1/payment-intents", async route => { await sending; await route.fallback(); });
    const suffix = `${width}-${dark ? "dark" : "light"}`;
    const evidence = { screen: "Platba a jazda", fixture: "Booking creation · deterministická odpoveď TAXIDO" };
    await accept(page);
    await page.mouse.move(0,0);
    await capture(page, info, { ...evidence, id: `payment-checkout-${suffix}`, state: "Checkout" });
    const action = page.getByRole("button", { name: checkoutAction, exact: true });
    await expect(action).toHaveText(checkoutAction);
    await expect(action).toHaveAccessibleDescription(/18,45\s*€/);
    await expect(page.locator("main")).not.toContainText(/Zrušiť výber|Objednávka vznikne po potvrdení/);
    const style = (node: Element) => {
      const css = getComputedStyle(node);
      return [css.backgroundColor,css.color,css.width,css.height,css.border,css.borderRadius,css.font,css.opacity];
    };
    const ready = await action.evaluate(style);
    await action.hover();
    const hovered = await action.evaluate(style);
    await action.click();
    const opening = page.getByRole("button", { name: "Otvárame platobnú bránu" });
    await expect(opening).toBeDisabled();
    // A new element replaces the button under the still pointer; Chrome applies :hover to it on a later frame.
    await expect.poll(() => opening.evaluate(style)).toEqual(hovered);
    await page.mouse.move(0,0);
    await expect.poll(() => opening.evaluate(style)).toEqual(ready);
    await expect(page.locator(".checkout-summary")).toHaveJSProperty("inert",true);
    await expect(page.locator(".checkout-summary button", { hasText: "Upraviť trasu" })).toBeDisabled();
    await expect(page.locator(".checkout-summary button", { hasText: "Zmeniť kategóriu" })).toBeDisabled();
    await expect(page.locator(".checkout-summary button:enabled")).toHaveCount(0);
    await expect(opening.locator(".flow-spinner")).toBeVisible();
    await expect(opening.locator(".flow-spinner")).toHaveCSS("animation-name", "none");
    await expect(page.locator(".checkout-summary")).toBeVisible();
    await expect(page.getByRole("button", { name: checkoutAction, exact: true })).toHaveCount(0);
    await capture(page, info, { ...evidence, id: `payment-preparing-${suffix}`, state: "Príprava platby" });
    release();
    await expect(page.getByRole("heading", { name: waiting })).toBeVisible();
    await expect.poll(() => state.intentReads).toBe(1);
    await expect(page.locator("nav:visible, footer:visible")).toHaveCount(0);
    await expect(page.locator(".payment-center .flow-spinner")).toBeVisible();
    await expect(page.locator(".payment-center .flow-spinner")).toHaveCSS("animation-name", "none");
    expect((await new AxeBuilder({ page }).include("main").analyze()).violations).toEqual([]);
    if (!finalReview) await capture(page, info, { ...evidence, id: `payment-verifying-${suffix}`, state: "Automatické overovanie platby" });
    const heading = page.getByRole("heading", { name: waiting });
    const before = await heading.boundingBox();
    state.intentStatus = "AUTHORIZED";
    await page.clock.runFor(3_100);
    await expect(page).toHaveURL(/\/jazda\/potvrdenie$/);
    await expect(page.getByRole("heading", { name: waiting })).toBeVisible();
    await page.clock.runFor(9_200);
    await expect(page.getByText("Výsledok platby sa zatiaľ overuje.", { exact: true })).toBeVisible();
    expect(await heading.boundingBox()).toEqual(before);
    await expect(page.getByRole("progressbar")).toHaveCount(0);
    if (!finalReview) await capture(page, info, { ...evidence, id: `payment-delayed-${suffix}`, state: "Autorizácia bez objednávky · dlhšie overovanie" });
    await trackingProvider(page);
    state.intentStatus = "BOOKING_CREATED";
    state.created = true;
    await page.clock.runFor(3_100);
    await expect(page).toHaveURL(order);
    await expect(page.getByRole("heading", { level: 1 })).toHaveText("Hľadáme vodiča");
    await expect(page.locator(".pickup-pulse")).toBeVisible();
    await expect(page.locator(".pickup-pulse").evaluate(node => getComputedStyle(node,"::before").animationName)).resolves.toBe("none");
    expect(await page.getByRole("progressbar").evaluate(node => getComputedStyle(node,"::after").animationName)).toBe("none");
    await expect(page.getByRole("progressbar")).not.toHaveAttribute("aria-valuenow");
    await expect(page.getByRole("button", { name: "Obnoviť stav", exact: true })).toHaveCount(0);
    await expect(page.locator("footer")).toHaveCount(0);
    await expect(page.locator("header nav [aria-current=page]")).toHaveText("Aktívna jazda");
    await expect(page.locator("header nav a[href='/pravne']")).toHaveCount(1);
    await expect(page.getByRole("button", {name:"Zrušiť objednávku"})).toBeInViewport();
    await expect(page.getByRole("link", {name:"Pomoc",exact:true})).toBeInViewport();
    await expect(page.getByText("Platba kartou",{exact:true})).toHaveCount(1);
    const map = (await page.locator(".pickup-view").boundingBox())!;
    expect(await page.getByRole("region", {name:"Mapa miesta nástupu"}).boundingBox()).toEqual(map);
    const panel = (await page.locator(".search-panel").boundingBox())!;
    if (width < 900) {
      expect(panel.y).toBeGreaterThanOrEqual(map.y + map.height - 1);
      expect(map.width).toBe(width);
      expect(map.height).toBeGreaterThan(0.42 * page.viewportSize()!.height);
    }
    else expect(panel.x).toBeGreaterThanOrEqual(map.x + map.width);
    await capture(page, info, { ...evidence, fixture: "Booking + Google Maps fixture · bez geografického podkladu", id: `payment-to-ride-${suffix}`, state: "Automatický prechod do hľadania vodiča" });
    expect(state.posts).toBe(1);
  });
}

for (const [status, payment, title] of [
  ["EXPIRED", "VOIDED", "Nenašli sme vodiča"],
  ["CANCELLED", "REFUNDED", "Objednávka zrušená"],
  ["COMPLETED", "RECONCILIATION_REQUIRED", "Jazda dokončená"],
  ["IN_PROGRESS", "CAPTURED", "Jazda prebieha"],
] as const) {
  test(`@visual-payment-transition ride ${status} remains authoritative with ${payment}`, async ({ page }, info) => {
    await page.setViewportSize({ width: 390, height: 844 });
    const state = await fixture(page, () => visualTime);
    state.status = status;
    state.paymentStatus = payment;
    await accept(page);
    await page.getByRole("button", { name: checkoutAction, exact: true }).click();
    await expect(page).toHaveURL(order);
    await expect(page.getByRole("heading", { level: 1 })).toHaveText(title);
    await expect(page.getByRole("group", { name: "Stav platby" }).getByRole("status")).toContainText("SANDBOX");
    if (status === "EXPIRED") {
      await expect(page.getByRole("link", { name: "Objednať ďalšiu jazdu" })).toHaveAttribute("href", "/jazda");
      await expect(page.getByText("Rezervácia sumy bola zrušená.", {exact:false})).toBeVisible();
      await expect(page.locator("header nav [aria-current=page]")).toHaveText("Moje jazdy");
      await expect(page.locator("footer")).toBeVisible();
    }
    await capture(page, info, { id: `payment-ride-${status.toLowerCase()}`, screen: "Detail jazdy", state: status, fixture: payment });
    expect(state.posts).toBe(1);
  });
}

test("@visual-payment-transition expired checkout restores the prior route and asks for a new price", async ({ page }, info) => {
  await page.setViewportSize({ width: 320, height: 740 });
  const state = await fixture(page, () => visualTime);
  state.intentStatus = "PENDING_AUTHORIZATION";
  await page.clock.install({ time: visualTime });
  state.control.quoteLifetime = 20_000;
  await accept(page);
  await page.getByRole("button", { name: checkoutAction, exact: true }).click();
  await expect(page.getByRole("heading", { name: waiting })).toBeVisible();
  await expect.poll(() => state.intentReads).toBe(1);
  state.intentStatus = "EXPIRED";
  await page.clock.fastForward(21_000);
  await expect(page.getByText("Platnosť platby vypršala.", { exact: true })).toBeVisible();
  await expect(page.locator(".checkout-summary")).toContainText("Economy");
  await expect(page.getByRole("button", { name: "Overiť aktuálnu cenu" })).toBeVisible();
  await expect(page.getByRole("button", { name: checkoutAction, exact: true })).toHaveCount(0);
  expect(state.posts).toBe(1);
  await capture(page, info, { id: "payment-expired-return", screen: "Checkout", state: "Vypršaná platba a cenová ponuka", fixture: "Booking creation" });
});

test("@visual-payment-transition canceled gateway returns to checkout after safe resolution", async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await forceDark(page);
  const state = await fixture(page, () => visualTime);
  state.intentStatus = "REJECTED";
  state.providerState = "CANCELED";
  await accept(page);
  await page.getByRole("button", { name: checkoutAction, exact: true }).click();
  await expect(page.getByText("Platba nebola dokončená.", { exact: true })).toBeVisible();
  await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toBeEnabled();
  await capture(page, info, { id: "payment-canceled-return", screen: "Checkout", state: "Platba nebola dokončená", fixture: "Booking creation · CANCELED, checkoutResolved" });
  expect(state.posts).toBe(1);
});

test("@visual-payment-transition blocked local recovery offers support without a financial action", async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 844 });
  const state = await fixture(page, () => visualTime);
  await page.addInitScript(key => sessionStorage.setItem(key, "fixture-corrupt"), RECOVERY_KEY);
  await page.goto("/platba/navrat");
  await expect(page.getByRole("heading", { name: "Výsledok platby sa nedá overiť" })).toBeVisible();
  await expect(page.getByRole("link", { name: "Kontaktovať podporu" })).toHaveAttribute("href", "/pomoc");
  await expect(page.getByRole("button", { name: checkoutAction, exact: true })).toHaveCount(0);
  expect(state.posts).toBe(0);
  await capture(page, info, { id: "payment-recovery-blocked", screen: "Platba", state: "Zablokovaná obnova", fixture: "Poškodený lokálny záznam" });
});

test("offline payment view waits for connectivity and resumes only with an owner GET", async ({ page }, info) => {
  await page.setViewportSize({width:390,height:844});
  await page.clock.install({ time: visualTime });
  const state = await fixture(page, () => visualTime);
  state.intentStatus = "PENDING_AUTHORIZATION";
  await accept(page);
  await page.evaluate(() => Object.defineProperty(navigator, "onLine", { configurable:true, value:false }));
  await page.getByRole("button", { name: checkoutAction, exact: true }).click();
  await expect(page.getByRole("heading", { name: waiting })).toBeVisible();
  await page.clock.runFor(15_000);
  expect(state.intentReads).toBe(0);
  await expect(page.locator(".payment-center").getByRole("status")).toContainText("Ste offline");
  await capture(page, info, { id:"payment-offline", screen:"Platba", state:"Výpadok siete", fixture:"navigator.onLine · bez ďalšieho POST" });
  state.intentStatus = "BOOKING_CREATED";
  state.created = true;
  await page.evaluate(() => {
    Object.defineProperty(navigator, "onLine", { configurable:true, value:true });
    window.dispatchEvent(new Event("online"));
  });
  await expect(page).toHaveURL(order);
  expect(state.posts).toBe(1);
});

test("restored tab recovers the same intent while a clean browser can open the owned booking", async ({ page, browser }) => {
  const state = await fixture(page, () => visualTime);
  state.intentStatus = "PENDING_AUTHORIZATION";
  await accept(page);
  await page.getByRole("button", { name: checkoutAction, exact: true }).click();
  await expect(page.getByRole("heading", { name: waiting })).toBeVisible();
  await expect.poll(() => state.intentReads).toBe(1);
  const retained = await page.evaluate(key => sessionStorage.getItem(key)!, RECOVERY_KEY);
  await page.close();
  const context = await browser.newContext({ baseURL:"http://127.0.0.1:3001" });
  const cleanContext = await browser.newContext({ baseURL:"http://127.0.0.1:3001" });
  try {
    const restored = await context.newPage();
    await restored.clock.setFixedTime(visualTime);
    const backend = await fixture(restored, () => visualTime);
    backend.created = true;
    backend.intentId = state.intentId;
    await restored.addInitScript(({key, value}) => {
      if (location.pathname === "/jazda/potvrdenie") sessionStorage.setItem(key,value);
    }, {key:RECOVERY_KEY,value:retained});
    await restored.goto("/platba/navrat");
    await expect(restored).toHaveURL(order);
    expect(backend.intentReads).toBe(1);
    expect(backend.posts + state.posts).toBe(1);

    const clean = await cleanContext.newPage();
    const discovery = await fixture(clean, () => visualTime);
    discovery.created = true;
    await clean.goto("/aktivna-jazda");
    const href = "/moje-jazdy/" + bookingFixture().bookingId;
    // A single active ride redirects immediately. Its stable link lives in the rides list.
    await expect(clean).toHaveURL(href);
    await clean.goto("/moje-jazdy");
    const link = clean.getByRole("link", { name: /Detail objednávky/ });
    await expect(link).toHaveAttribute("href",href);
    await link.click();
    await expect(clean).toHaveURL(order);
    await expect(clean.getByRole("heading", { level: 1 })).toHaveText("Hľadáme vodiča");
    expect(discovery.posts).toBe(0);
  } finally { await Promise.all([context.close(),cleanContext.close()]); }
});

test("slow gateway keeps one request and exposes help, unavailable map preserves cancellation", async ({page}, info) => {
  await page.setViewportSize({width:320,height:740});
  await page.clock.install({time:visualTime});
  const state = await fixture(page, () => visualTime);
  let release!: () => void;
  const gate = new Promise<void>(resolve => { release = resolve; });
  await page.route("**/api/v1/payment-intents", async route => { await gate; await route.fallback(); });
  await accept(page);
  await page.getByRole("button", {name:checkoutAction,exact:true}).dblclick();
  await page.clock.runFor(8_500);
  await expect(page.getByRole("button", {name:"Otvárame platobnú bránu"})).toBeDisabled();
  await expect(page.getByRole("link", {name:"Pomoc s platbou"})).toBeVisible();
  if (!finalReview) await capture(page, info, {id:"payment-slow",screen:"Checkout",state:"Pomalá odpoveď",fixture:"Pozdržaný POST"});
  release();
  await expect(page.getByText("Mapa nástupu nie je dostupná.")).toBeVisible();
  await expect(page.getByRole("heading", {name:"Hľadáme vodiča"})).toBeVisible();
  await capture(page, info, {id:"payment-no-map",screen:"Jazda",state:"Nedostupná mapa",fixture:"Vypnutá konfigurácia"});
  await page.getByRole("button", {name:"Zrušiť objednávku"}).click();
  await expect(page.getByRole("dialog", {name:"Potvrdenie storna"})).toBeVisible();
  await page.getByRole("button", {name:"Ponechať objednávku"}).click();
  await page.context().setOffline(true);
  await expect(page.getByRole("heading", {name:"Ste offline"})).toBeVisible();
  await expect(page.getByRole("progressbar")).toHaveCount(0);
  await page.context().setOffline(false);
  await page.reload();
  await expect(page.getByRole("heading", {name:"Hľadáme vodiča"})).toBeVisible();
  state.status = "CANCELLED";
  await page.clock.runFor(11_000);
  await expect(page.getByRole("heading", {name:"Objednávka zrušená"})).toBeVisible();
  await expect(page.getByRole("progressbar")).toHaveCount(0);
  expect(state.posts).toBe(1);
});

test("expired search does not promise release while payment is still authorized", async ({ page }, info) => {
  const state = await fixture(page, () => visualTime);
  state.status = "EXPIRED";
  state.paymentStatus = "AUTHORIZED";
  await accept(page);
  await page.getByRole("button", { name: checkoutAction, exact: true }).click();
  await expect(page.getByRole("heading", { name:"Nenašli sme vodiča" })).toBeVisible();
  const status = page.getByRole("group", {name:"Stav platby"}).getByRole("status");
  await expect(status).toHaveText("SANDBOX · Uvoľňujeme rezerváciu.");
  if (process.env.TAXIDO_ARCHITECTURE_CAPTURE === "1")
    await capture(page, info, {id:"driver-unavailable",screen:"Objednávka",state:"Vodič sa nenašiel",fixture:"Platobný lifecycle"});
  await page.getByRole("link", {name:"Objednať ďalšiu jazdu"}).click();
  await expect(page).toHaveURL(/\/jazda$/);
  expect(state.posts).toBe(1);
});

test("pickup map failure leaves a compact panel with cancellation and help", async ({page}) => {
  await page.setViewportSize({width:390,height:844});
  const state = await fixture(page, () => visualTime);
  await accept(page);
  await trackingProvider(page, "map");
  await page.evaluate(() => Object.assign(window, { __routeGoogleFailure: "map" }));
  await page.getByRole("button", { name:checkoutAction,exact:true }).click();
  await expect(page.locator(".pickup-error")).toBeVisible();
  expect((await page.locator(".pickup-view").boundingBox())!.height).toBeLessThan(110);
  await expect(page.getByRole("button", {name:"Zrušiť objednávku"})).toBeInViewport();
  await expect(page.getByRole("link", {name:"Pomoc",exact:true})).toBeInViewport();
  await page.getByRole("button", {name:"Otvoriť navigáciu"}).click();
  await expect(page.getByRole("link",{name:"Aktívna jazda",exact:true})).toHaveAttribute("aria-current","page");
  await page.getByRole("link",{name:"Právne informácie"}).click();
  await expect(page).toHaveURL(/\/pravne$/);
  await expect(page.getByRole("contentinfo").getByRole("button", { name: "Nastavenia cookies", exact: true })).toBeVisible();
  expect(state.posts).toBe(1);
});
