import { expect } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
import { fixture as authFixture } from "../fixtures/auth.ts";
import { fixture as publicFixture } from "../fixtures/production-pages.ts";
import { fixture as profileFixture } from "../fixtures/profile.ts";
import { fixture as routeFixture } from "../fixtures/route.ts";
import { accept, fixture as checkoutFixture } from "../fixtures/booking-create.ts";
import { fixture as detailFixture, trackingProvider } from "../fixtures/booking-detail.ts";
import { bookingFixture } from "../fixtures/booking.ts";
import { focusAddress, rideStatus, selectFixtureLocation } from "../fixtures/route-ui";
import { rideParityFixture } from "../fixtures/ride-parity.ts";
import { capture, forceDark, test, visualTime } from "../fixtures/visual.ts";

const publicScreens = [
  ["landing", "Landing", "/", 1440, 950],
  ["driver", "Driver registration information", "/pre-vodicov", 1280, 900],
  ["help", "Help and support", "/pomoc", 1024, 768],
  ["legal", "Legal overview", "/pravne", 768, 900],
  ["privacy", "Privacy", "/pravne/sukromie", 1920, 1080],
  ["cookies", "Cookie policy", "/pravne/cookies", 320, 640],
  ["registration", "Registration", "/registracia", 430, 844],
  ["verify-email", "Account verification", "/overenie-emailu", 375, 667],
  ["reset-request", "Password recovery", "/obnova-hesla", 390, 844],
  ["reset-without-link", "New password", "/nove-heslo", 390, 844],
  ["checkout-direct", "Checkout guard", "/jazda/potvrdenie", 1024, 768],
] as const;

for (const [id, screen, route, width, height] of publicScreens) {
  test(`@visual-audit ${id}`, async ({ page }, info) => {
    await page.setViewportSize({ width, height });
    await authFixture(page);
    await page.goto(route);
    await expect(page.getByRole("heading", { level: 1 }).first()).toBeVisible();
    if (id === "reset-without-link") {
      await expect(page.getByText("Odkaz je neplatný, použitý alebo expirovaný.", { exact: false })).toHaveCSS("background-color", "rgb(254, 226, 226)");
    }
    await capture(page, info, { id, screen, state: "Initial entry", fixture: "auth · anonymous" });
  });
}

for (const [width, height, dark] of [[320, 640, false], [768, 900, false], [1920, 1080, true]] as const) {
  test(`@visual-audit vehicle geometry at ${width}`, async ({ page }, info) => {
    await page.setViewportSize({ width, height });
    if (dark) await forceDark(page);
    await checkoutFixture(page, () => visualTime);
    await page.goto("/jazda");
    await selectFixtureLocation(page, "cieľa", "48.2", "17.2");
    await selectFixtureLocation(page, "vyzdvihnutia", "48.1", "17.1");
    const economy = page.getByRole("button", { name: "Vybrať Economy", exact: true });
    await economy.click();
    await expect(page.locator(".route-form-panel")).toBeVisible();
    const clipped = await page.locator(".vehicle-option").evaluateAll(cards => cards.flatMap(card => {
      const bounds = card.getBoundingClientRect();
      return [...card.querySelectorAll("img,.vehicle-top,.vehicle-name,.vehicle-amount,.vehicle-description,.selection-dot")]
        .filter(item => {
          const box = item.getBoundingClientRect();
          return box.left < bounds.left || box.right > bounds.right || box.top < bounds.top || box.bottom > bounds.bottom
            || item.scrollWidth > item.clientWidth + 1;
        }).map(item => item.className);
    }));
    expect(clipped).toEqual([]);
    await capture(page, info, { id: `vehicles-${width}`, screen: "Vehicle selection", state: "Selected", fixture: "booking-create · ride-options" });
  });
}

test("@visual-audit short mobile menu and expanded cookie notice", async ({ page }, info) => {
  await page.setViewportSize({ width: 320, height: 640 });
  await publicFixture(page, false, false);
  await page.goto("/");
  await page.getByRole("button", { name: "Podrobnosti o cookies", exact: true }).click();
  await expect(page.locator(".cookie-expanded")).toBeVisible();
  await capture(page, info, { id: "cookie-notice", screen: "Cookie consent", state: "Expanded", fixture: "production-pages · fresh consent" });
  await page.getByRole("button", { name: "Rozumiem, pokračovať" }).click();
  const toggle = page.getByRole("button", { name: "Menu", exact: true });
  const bounds = await toggle.boundingBox();
  expect(bounds!.width).toBeGreaterThanOrEqual(44);
  expect(bounds!.x + bounds!.width).toBeLessThanOrEqual(320);
  await toggle.click();
  await expect(page.getByRole("dialog", { name: "Menu" }).getByRole("button", { name: "Pre vodičov", exact: true })).toBeVisible();
  await capture(page, info, { id: "mobile-menu", screen: "Mobile navigation", state: "Expanded", fixture: "production-pages · anonymous" });
});

test("@visual-audit authentication forms and verification feedback", async ({ page }, info) => {
  await authFixture(page);
  await page.setViewportSize({ width: 375, height: 667 });
  await page.goto("/prihlasenie");
  const email = page.getByRole("textbox", { name: "Emailová adresa" });
  await email.fill("fixture@example.test");
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("wrong");
  await page.getByRole("main").getByRole("button", { name: "Prihlásiť sa", exact: false }).click();
  await expect(page.locator(".auth-notice")).toContainText("Prihlásenie sa nepodarilo");
  await expect(page.locator(".auth-notice p")).toHaveCSS("color", "rgb(185, 28, 28)");
  await expect(page.locator(".auth-notice p")).toHaveCSS("background-color", "rgb(254, 226, 226)");
  await capture(page, info, { id: "sign-in-rejected", screen: "Sign-in", state: "Invalid credentials", fixture: "auth · HTTP 401" });
  await page.goto("/registracia");
  await email.fill("fixture@example.test");
  await page.getByRole("button", { name: "Poslať overovací kód" }).click();
  await expect(page).toHaveURL(/overenie-emailu$/);
  await expect(page.getByRole("textbox", { name: "Overovací kód" })).toBeVisible();
  await capture(page, info, { id: "verification-code", screen: "Account verification", state: "Code requested", fixture: "auth · registration accepted" });
  await page.getByRole("textbox", { name: "Overovací kód" }).fill("123456");
  await page.getByRole("button", { name: "Overiť email" }).click();
  await expect(page.getByRole("textbox", { name: "Potvrdenie hesla" })).toBeVisible();
  await capture(page, info, { id: "registration-password", screen: "Account password", state: "Email verified", fixture: "auth · code accepted" });
});

test("@visual-audit authentication notice meanings in forced dark", async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await forceDark(page);
  await authFixture(page);
  await page.goto("/nove-heslo");
  const invalid = page.getByText("Odkaz je neplatný, použitý alebo expirovaný.", { exact: false });
  await expect(invalid).toHaveCSS("color", "rgb(252, 165, 165)");
  await expect(invalid).toHaveCSS("background-color", "rgb(69, 10, 10)");
  await expect(invalid.getByRole("button")).toHaveCSS("color", "rgb(252, 165, 165)");
  expect((await new AxeBuilder({ page }).include("main").analyze()).violations).toEqual([]);
  await capture(page, info, { id: "reset-without-link-dark", screen: "New password", state: "Invalid link", fixture: "auth · anonymous" });

  await invalid.getByRole("button").click();
  await page.getByRole("textbox", { name: "Emailová adresa" }).fill("fixture@example.test");
  await page.getByRole("button", { name: "Obnoviť heslo", exact: false }).click();
  const sent = page.getByText("Ak je obnova účtu dostupná,", { exact: false });
  await expect(sent).toHaveCSS("color", "rgb(147, 197, 253)");
  await expect(sent).toHaveCSS("background-color", "rgb(23, 37, 84)");
  expect((await new AxeBuilder({ page }).include("main").analyze()).violations).toEqual([]);
});

test("@visual-audit account profile and settings", async ({ page }, info) => {
  await page.setViewportSize({ width: 768, height: 900 });
  await forceDark(page);
  await profileFixture(page);
  await page.goto("/ucet");
  await expect(page.getByRole("textbox", { name: "Meno", exact: true })).toHaveValue("Ján");
  await capture(page, info, { id: "account-profile", screen: "Account", state: "Personal information", fixture: "profile" });
  await page.getByRole("button", { name: "Nastavenia", exact: true }).click();
  await expect(page.getByLabel("Preferovaný jazyk")).toBeVisible();
  await capture(page, info, { id: "account-settings", screen: "Account settings", state: "Settings tab", fixture: "profile" });
});

test("@visual-audit account session loading", async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 740 });
  await publicFixture(page, false);
  let release!: () => void;
  const pending = new Promise<void>(resolve => { release = resolve; });
  await page.route("**/api/v1/web/auth/me", async route => {
    await pending;
    await route.fulfill({ status: 401, json: { code: "UNAUTHENTICATED" } });
  });
  try {
    await page.goto("/ucet");
    const signIn = page.getByRole("main").getByRole("button", { name: "Prihlásenie", exact: true });
    await expect(signIn).toBeDisabled();
    await capture(page, info, { id: "account-loading", screen: "Account", state: "Session loading · sign-in disabled", fixture: "production-pages · held session GET" });
    release();
    await expect(signIn).toBeEnabled();
  } finally {
    release();
  }
});

for (const [id, mode, message] of [
  ["route-provider-off", "off", "Mapa je vypnutá"],
  ["route-provider-error", "error", "Mapa aj vyhľadávanie adries sú momentálne nedostupné"],
] as const) {
  test(`@visual-audit ${id}`, async ({ page }, info) => {
    await page.setViewportSize({ width: 430, height: 740 });
    const state = await routeFixture(page, mode !== "off");
    state.bootstrapFailure = mode === "error";
    await page.goto("/jazda");
    await expect(page.getByText(message, { exact: false }).first()).toBeVisible();
    await expect(page.locator(".ride-offers")).toHaveCount(0);
    await capture(page, info, { id, screen: "Route planner", state: `Provider ${mode} · incomplete route`, fixture: "route" });
  });
}

test("@visual-audit Places loading and selected address, map dialog and focus return", async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 700 });
  const state = await routeFixture(page, true);
  await page.goto("/jazda");
  const address = page.locator("gmp-basic-place-autocomplete").first().getByRole("textbox", { name: "Miesto vyzdvihnutia" });
  await address.fill("slow");
  await address.press("Enter");
  await expect(page.getByText("Načítavame miesto…")).toBeVisible();
  const limitations = "Deterministic Google JavaScript test double without geographic imagery.";
  await capture(page, info, { id: "place-loading", screen: "Address search", state: "Loading place details", fixture: "route · google-provider.js", limitations });
  await address.fill("opaque-id");
  await address.press("Enter");
  await expect(page.locator("gmp-place-address")).toHaveText("Hodžovo námestie, Bratislava");
  await capture(page, info, { id: "place-selected", screen: "Address search", state: "Selected address", fixture: "route · google-provider.js", limitations });
  await selectFixtureLocation(page, "cieľa", "48.2", "17.2");
  await focusAddress(page, "pickup");
  const expand = page.getByRole("button", { name: "Nástup na mape", exact: true });
  await expand.click();
  const dialog = page.getByRole("dialog", { name: "Vyberte miesto nástupu" });
  await expect(dialog).toBeVisible();
  await expect(dialog.getByRole("button", { name: "Potvrdiť miesto nástupu" })).toBeDisabled();
  await page.evaluate(() => Reflect.get(window, "__routeGoogle").instances[0].emit("click", { latLng: { lat: () => 48.16, lng: () => 17.12 } }));
  await expect(dialog.getByRole("button", { name: "Potvrdiť miesto nástupu" })).toBeEnabled();
  await capture(page, info, { id: "map-dialog", screen: "Map selection", state: "Expanded · point required", fixture: "route · google-provider.js", limitations, component: dialog });
  await page.keyboard.press("Escape");
  await expect(dialog).toHaveCount(0);
  await expect(page.locator(".address-field:focus-within")).toHaveCount(1);
  expect(state.external).toEqual([]);
});

test("@visual-audit checkout payment return and unavailable CARD", async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 740 });
  const state = await checkoutFixture(page, () => visualTime);
  state.cardEnabled = false;
  await accept(page);
  await expect(page.getByText("Platba kartou momentálne nie je dostupná.", { exact: false })).toBeVisible();
  await capture(page, info, { id: "checkout-unavailable", screen: "Checkout", state: "CARD unavailable", fixture: "booking-create · methods disabled" });
  await page.goto("/platba/navrat");
  await expect(page).toHaveURL(/jazda\/potvrdenie$/);
  await expect(page.locator("main")).toContainText("Výber jazdy nie je platný");
  await capture(page, info, { id: "payment-return", screen: "Payment return", state: "Return without an owned intent", fixture: "booking-create", requestedRoute: "/platba/navrat" });
  expect(state.posts).toBe(0);
});

for (const [status, message] of [
  ["AUTHORIZED", "Suma rezervovaná."],
  ["CAPTURED", "Platba úspešná."],
  ["VOIDED", "Rezervácia sumy bola zrušená."],
  ["REFUNDED", "Platba bola vrátená."],
  ["RECONCILIATION_REQUIRED", "Výsledok platby sa zatiaľ overuje."],
] as const) {
  test(`@visual-audit payment ${status}`, async ({ page }, info) => {
    await page.setViewportSize({ width: 390, height: 844 });
    const state = await checkoutFixture(page, () => visualTime);
    state.paymentStatus = status;
    await accept(page);
    await page.getByRole("button", { name: "Pokračovať k platbe", exact: true }).click();
    await expect(page).toHaveURL(/\/moje-jazdy\/[0-9a-f-]{36}$/);
    const detail = page.locator(".driver-search");
    await expect(detail.getByRole("heading", { level: 1 })).toHaveText(status === "AUTHORIZED" ? "Hľadáme vodiča" : "Objednávka prijatá; vodič zatiaľ nepriradený");
    await expect(detail.getByRole("group", { name: "Stav platby" }).getByRole("status")).toHaveText("SANDBOX · " + message);
    await expect(detail.getByText("18,45 €", { exact: false })).toBeVisible();
    await expect(detail.getByRole("button", { name: "Skontrolovať stav" })).toHaveCount(0);
    expect(state.posts).toBe(1);
    await capture(page, info, { id: `payment-${status.toLowerCase()}`, screen: "Payment status", state: status, fixture: "booking-create · synthetic payment" });
  });
}

for (const [status, message] of [
  ["PENDING_AUTHORIZATION", "Overujeme rezerváciu platby"],
  ["REJECTED", "Platba zamietnutá."],
  ["UNKNOWN", "Overujeme rezerváciu platby"],
  ["EXPIRED", "Platnosť platby vypršala."],
] as const) {
  test(`@visual-audit payment intent ${status}`, async ({ page }, info) => {
    await page.setViewportSize({ width: 390, height: 740 });
    const state = await checkoutFixture(page, () => visualTime);
    state.intentStatus = status;
    await accept(page);
    await page.getByRole("button", { name: "Pokračovať k platbe", exact: true }).click();
    await expect(page.getByText(message, { exact: true })).toBeVisible();
    if (status === "REJECTED" || status === "EXPIRED") {
      const acceptPrice = page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ });
      await expect(acceptPrice).toBeEnabled();
      await acceptPrice.focus();
      await expect(acceptPrice).toBeFocused();
    } else await expect(page.getByRole("button", { name: "Skontrolovať stav" })).toHaveCount(0);
    expect(state.created).toBe(false);
    expect(state.posts).toBe(1);
    await capture(page, info, { id: `intent-${status.toLowerCase().replaceAll("_", "-")}`, screen: "Payment status", state: status,
      fixture: "booking-create · synthetic payment intent" });
  });
}

test("@visual-audit active rides empty and session expired", async ({ page }, info) => {
  await page.setViewportSize({ width: 375, height: 667 });
  const state = await publicFixture(page);
  await page.goto("/aktivna-jazda");
  await expect(page.getByText("Momentálne nemáte aktívnu jazdu.", { exact: true })).toBeVisible();
  await capture(page, info, { id: "active-empty", screen: "Active rides", state: "Empty", fixture: "production-pages · empty ACTIVE list" });
  state.authenticated = false;
  await page.evaluate(() => {
    const channel = new BroadcastChannel("taxido-web-session");
    channel.postMessage("logout");
    channel.close();
  });
  await expect(page.getByRole("heading", { name: "Prihláste sa a pozrite si svoje jazdy" })).toBeVisible();
  await capture(page, info, { id: "active-session-ended", screen: "Active rides", state: "Session ended", fixture: "production-pages · session invalidation" });
});

test("@visual-audit driver tracking", async ({ page }, info) => {
  await page.setViewportSize({ width: 390, height: 844 });
  const state = await detailFixture(page, () => visualTime);
  state.status = "ASSIGNED";
  state.gpsMode = "valid";
  state.gpsTtl = 45000;
  const provider = await trackingProvider(page);
  await page.goto("/moje-jazdy/" + bookingFixture().bookingId);
  await expect(page.getByText("TEST04D", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "Sledovať vodiča", exact: true }).click();
  await page.getByRole("button", { name: "Zobraziť vodiča na mape", exact: true }).click();
  await expect(page.getByRole("button", { name: "Vycentrovať vodiča", exact: true })).toBeEnabled();
  expect(provider.bootstrap).toBe(1);
  await capture(page, info, { id: "tracking-driver", screen: "Driver tracking", state: "Map open · verified synthetic position",
    fixture: "booking-detail · google-provider.js", limitations: "Google JavaScript test double without geographic imagery." });
});

test("@visual-audit ride history and completed detail", async ({ page }, info) => {
  await page.setViewportSize({ width: 1280, height: 900 });
  const { id } = await rideParityFixture(page, "history", visualTime);
  await page.goto("/moje-jazdy");
  await page.getByRole("button", { name: "História jázd", exact: true }).click();
  await expect(page.getByRole("link", { name: "Detail objednávky " + id })).toBeVisible();
  await capture(page, info, { id: "ride-history", screen: "Ride history", state: "Populated", fixture: "ride-parity" });
  await page.getByRole("link", { name: "Detail objednávky " + id }).click();
  await expect(rideStatus(page, "COMPLETED")).toBeVisible();
  await expect(page.getByText("Testovací vodič")).toBeVisible();
  await capture(page, info, { id: "ride-completed", screen: "Ride detail", state: "Completed · rating and payment information", fixture: "ride-parity" });
});

for (const status of ["SEARCHING", "ASSIGNED", "ARRIVED", "IN_PROGRESS", "CANCELLED", "ABORTED", "EXPIRED", "WAITING_PAYMENT"]) {
  test(`@visual-audit ride ${status}`, async ({ page }, info) => {
    await page.setViewportSize({ width: 390, height: 844 });
    const state = await detailFixture(page, () => visualTime);
    state.status = status;
    await page.goto("/moje-jazdy/" + bookingFixture().bookingId);
    await expect(rideStatus(page, status)).toBeVisible();
    if (status === "WAITING_PAYMENT") {
      const payment = page.getByRole("group", { name: "Stav platby" });
      await expect(payment).toContainText("Platba kartou");
      await expect(payment).toContainText("Čakáme na potvrdenie platby.");
      await expect(page.getByRole("link", { name: "Objednať ďalšiu jazdu" })).toHaveCount(0);
      await expect(page.getByRole("button", { name: "Obnoviť stav", exact: true })).toHaveClass("btn");
    }
    if (status !== "SEARCHING") await expect(page.getByRole("button", { name: "Obnoviť stav", exact: true })).toBeEnabled();
    if (["ASSIGNED", "ARRIVED", "IN_PROGRESS"].includes(status)) await expect(page.getByText("TEST04D", { exact: true })).toBeVisible();
    await capture(page, info, { id: `ride-${status.toLowerCase().replaceAll("_", "-")}`, screen: "Ride detail", state: status, fixture: "booking-detail" });
    if (status === "SEARCHING") {
      await page.getByRole("button", { name: "Zrušiť objednávku", exact: true }).click();
      await expect(page.getByRole("button", { name: "Áno, požiadať o zrušenie" })).toBeVisible();
      await capture(page, info, { id: "ride-cancel-confirmation", screen: "Ride cancellation", state: "Confirmation", fixture: "booking-detail" });
    }
    expect(state.posts).toBe(0);
  });
}
