import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { expect, test as base, type Locator, type Page, type TestInfo } from "@playwright/test";

export const visualTime = Date.parse("2026-12-15T10:00:00+01:00");
export const test = base.extend({
  page: async ({ context, page, baseURL }, run) => {
    const origin = new URL(baseURL!).origin;
    const unexpected: string[] = [];
    // Page routes from the existing fixtures take priority over this fallback.
    await context.route("**/*", route => {
      const url = new URL(route.request().url());
      if (url.origin === origin && !url.pathname.startsWith("/api/v1/")) return route.continue();
      unexpected.push(url.origin === origin ? url.pathname : url.origin);
      return route.abort("blockedbyclient");
    });
    await page.clock.setFixedTime(visualTime);
    await run(page);
    expect(unexpected, "Requests missing a local fixture").toEqual([]);
  },
});
test.use({
  locale: "sk-SK",
  timezoneId: "Europe/Bratislava",
  deviceScaleFactor: 1,
  reducedMotion: "reduce",
  colorScheme: "light",
  serviceWorkers: "block",
});

export async function forceDark(page: Page) {
  await page.addInitScript(() => {
    document.addEventListener("DOMContentLoaded", () => document.documentElement.classList.add("dark"), { once: true });
  });
}

type Capture = {
  id: string;
  screen: string;
  state: string;
  fixture: string;
  critical?: boolean;
  component?: Locator;
  limitations?: string;
  requestedRoute?: string;
};

export async function capture(page: Page, info: TestInfo, row: Capture) {
  const { id, screen, state, fixture, critical = false, component, limitations = "", requestedRoute } = row;
  const name = `${id}.png`;
  const target = component ?? page;
  const options = { animations: "disabled", caret: "hide", scale: "css" } as const;
  await page.evaluate(async () => {
    await document.fonts.ready;
    await Promise.all([...document.images].filter(image => image.loading !== "lazy").map(image => image.decode()));
  });
  const viewport = page.viewportSize()!;
  const theme = await page.locator("html").evaluate(html => html.classList.contains("dark") ? "Forced .dark" : "Light");
  // The payment wait shows no footer, so only rendered marks count.
  const wordmarks = page.locator(".wordmark:visible");
  const tone = theme === "Light" ? "light" : "dark";
  await expect(wordmarks.first()).toBeVisible();
  // Every mark shows the theme asset, except in the landing header, which is black in both themes.
  const landingHeader = ".tx-home:has(.opening) header .wordmark";
  await expect(page.locator(`${landingHeader} img:visible[src$="-dark.webp"]`)).toHaveCount(await page.locator(landingHeader).count());
  await expect(page.locator(`.wordmark:not(${landingHeader}) img:visible[src$="-${tone}.webp"]`))
    .toHaveCount(await wordmarks.count() - await page.locator(landingHeader).count());
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(viewport.width);

  const capturing = process.env.TAXIDO_VISUAL_CAPTURE === "1";
  const approvalPath = info.snapshotPath("approval.json", { kind: "screenshot" });
  const approved = !capturing && critical && existsSync(approvalPath);
  if (approved) {
    const approval = JSON.parse(readFileSync(approvalPath, "utf8"));
    expect(approval).toMatchObject({ status: "Approved", platform: process.platform, decision: expect.stringMatching(/\S/) });
    expect(approval.screenshots).toContain(name);
    expect(existsSync(info.snapshotPath(name, { kind: "screenshot" })), name).toBe(true);
    if (component) await expect(component).toHaveScreenshot(name, options);
    else await expect(page).toHaveScreenshot(name, { ...options, fullPage: true });
  }
  if (!capturing) return;
  // Two equal consecutive paints protect candidate capture as well as approved comparisons.
  const screenshot = () => component ? target.screenshot(options) : page.screenshot({ ...options, fullPage: true });
  let previous = await screenshot();
  await expect.poll(async () => {
    const current = await screenshot();
    const stable = current.equals(previous);
    previous = current;
    return stable;
  }, { message: `Stable candidate paint for ${id}` }).toBe(true);
  writeFileSync(info.outputPath(name), previous);
  writeFileSync(info.outputPath(`${id}.visual.json`), JSON.stringify({
    id, screen, state, fixture, critical, limitations, theme, viewport,
    route: new URL(page.url()).pathname, requestedRoute, mode: "PRODUCTION_FIXTURE",
    browser: page.context().browser()?.version(), capture: component ? "Component" : "Full page",
    image: name,
  }));
}
