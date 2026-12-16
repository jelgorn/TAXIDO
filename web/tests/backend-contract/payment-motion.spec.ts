import { expect } from "@playwright/test";
import { accept, fixture } from "../fixtures/booking-create";
import { trackingProvider } from "../fixtures/booking-detail";
import { test, visualTime } from "../fixtures/visual";

const checkoutAction = "Pokračovať k platbe";
const recording = process.env.TAXIDO_PAYMENT_VIDEO === "1";
test.use({ reducedMotion:"no-preference", viewport:{width:390,height:844},
  video: recording ? {mode:"on",size:{width:390,height:844}} : "off" });

test("animated checkout via intercepted gateway and owner recovery", async ({page}) => {
  await page.clock.install({ time: visualTime });
  const state = await fixture(page, () => visualTime);
  state.intentStatus = "PENDING_AUTHORIZATION";
  state.gwUrl = "https://gw.sandbox.gopay.com/gw/v3/checkout?token=contract-test";
  await page.route(state.gwUrl, route => route.fulfill({ contentType:"text/html", body:
    '<meta charset="utf-8"><title>GoPay fixture</title><body style="display:grid;place-content:center;text-align:center;font:16px system-ui;background:#111;color:white"><strong style="color:#ffd200">FIXTURE · GoPay</strong><p>Simulovaný návrat do TAXIDO</p></body>' }));
  let release!: () => void;
  const sending = new Promise<void>(resolve => { release = resolve; });
  await page.route("**/api/v1/payment-intents", async route => { await sending; await route.fallback(); });
  await accept(page);
  if (recording) await page.waitForTimeout(1800);
  await page.getByRole("button", { name:checkoutAction, exact:true }).click();
  await expect(page.locator(".gateway-opening .flow-spinner")).toHaveCSS("animation-name","flow-spin");
  if (recording) await page.waitForTimeout(1800);
  release();
  await expect(page).toHaveTitle("GoPay fixture");
  if (recording) await page.waitForTimeout(1200);
  state.gwUrl = null;
  state.intentStatus = "AUTHORIZED";
  await trackingProvider(page);
  await page.goto("/platba/navrat?state=ignored");
  await expect(page.locator(".payment-center .flow-spinner")).toHaveCSS("animation-name","flow-spin");
  await expect.poll(() => state.intentReads).toBe(1);
  await expect(page.getByText("Po potvrdení platby začneme hľadať vášho vodiča.")).toBeVisible();
  state.created = true;
  state.intentStatus = "BOOKING_CREATED";
  await expect(page.getByRole("heading", {name:"Hľadáme vodiča"})).toBeVisible();
  await expect(page.locator(".pickup-pulse")).toBeVisible();
  expect(await page.locator(".pickup-pulse").evaluate(node => getComputedStyle(node,"::before").animationName)).toBe("flow-pulse");
  expect(await page.locator(".search-track").evaluate(node => getComputedStyle(node,"::after").animationName)).toBe("flow-sweep");
  expect(await page.evaluate(() => {
    const maps = (window as unknown as {__routeGoogle:{markers:{position:unknown}[]}}).__routeGoogle;
    return maps.markers.map(marker => marker.position);
  })).toEqual([{lat:48.1,lng:17.1}]);
  if (recording) await page.waitForTimeout(3400);
  expect(state.posts).toBe(1);
});
