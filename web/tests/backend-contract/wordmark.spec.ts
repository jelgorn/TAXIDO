import { expect, type Locator } from "@playwright/test";
import { fixture as authFixture } from "../fixtures/auth.ts";
import { capture, forceDark, test } from "../fixtures/visual.ts";

const widths = [320, 375, 390, 430, 768, 1024, 1280, 1440, 1920];

async function expectWordmark(link: Locator, tone: "dark" | "light", width: number) {
  await expect(link).toHaveAccessibleName("TAXIDO – úvod");
  await expect(link).toHaveAttribute("href", "/");
  const active = link.locator(`img[src$="-${tone}.webp"]`);
  const inactive = link.locator(`img[src$="-${tone === "dark" ? "light" : "dark"}.webp"]`);
  await expect(active).toBeVisible();
  await expect(inactive).toBeHidden();
  const image = await active.evaluate(async (img: HTMLImageElement) => {
    await img.decode();
    const rect = img.getBoundingClientRect();
    const slot = img.parentElement!.getBoundingClientRect();
    return {
      natural: [img.naturalWidth, img.naturalHeight],
      width: rect.width,
      height: rect.height,
      contained: rect.left >= slot.left && rect.right <= slot.right && rect.top >= slot.top && rect.bottom <= slot.bottom + 0.02,
      background: getComputedStyle(img).backgroundColor,
      filter: getComputedStyle(img).filter,
    };
  });
  expect(image.natural).toEqual([923, 232]);
  expect(image.width).toBe(width);
  expect(image.width / image.height).toBeCloseTo(923 / 232, 2);
  expect(image.contained).toBe(true);
  expect(image.background).toBe("rgba(0, 0, 0, 0)");
  expect(image.filter).toBe("none");
}

for (const width of widths) {
  for (const dark of [false, true]) {
    const tone = dark ? "dark" : "light";
    test(`@visual-wordmark ${width}px ${tone}`, async ({ page }, info) => {
      await page.setViewportSize({ width, height: 950 });
      if (dark) await forceDark(page);
      await authFixture(page);
      await page.goto("/");
      const header = page.getByRole("banner");
      const footer = page.getByRole("contentinfo");
      await expect(header).toHaveCSS("height", width < 1024 ? "73px" : "87px");
      await expect(header).toHaveCSS("background-color", "rgb(16, 16, 16)");
      await expect(footer).toHaveCSS("background-color", dark ? "rgb(35, 35, 35)" : "rgb(245, 245, 245)");
      const wide = width <= 768 ? 105 : width <= 1024 ? 104 : 126;
      // The landing header is black in both themes, so it always carries the light-on-dark asset.
      await expectWordmark(header.getByRole("link", { name: "TAXIDO – úvod" }), "dark", width <= 540 ? 85 : wide);
      await expectWordmark(footer.getByRole("link", { name: "TAXIDO – úvod" }), tone, width <= 540 ? 88 : wide);
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width);
      if (dark && width === 1440) {
        await capture(page, info, { id: "landing-dark", screen: "Landing", state: "Initial entry", fixture: "auth · anonymous" });
      }

      await page.goto("/prihlasenie");
      const brand = header.getByRole("link", { name: "TAXIDO – úvod" });
      await expect(header).toHaveCSS("height", width < 1024 ? "73px" : "87px");
      await expectWordmark(brand, tone, width <= 540 ? 85 : wide);
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width);
      await brand.press("Enter");
      await expect(page).toHaveURL("/");
    });
  }
}

test("wordmark reserves layout before image decode", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await forceDark(page);
  await authFixture(page);
  let release!: () => void;
  const response = new Promise<void>(resolve => { release = resolve; });
  await page.route("**/taxido-wordmark-dark.webp", async route => {
    await response;
    await route.continue();
  });
  const active = page.locator("header img[src$='-dark.webp']");
  const header = page.getByRole("banner");
  try {
    await page.goto("/", { waitUntil: "domcontentloaded" });
    await expect(active).toBeVisible();
    await expect(page.locator("header img[src$='-light.webp']")).toBeHidden();
    expect(await active.evaluate((img: HTMLImageElement) => img.complete)).toBe(false);
    const before = [await header.boundingBox(), await active.boundingBox()];
    release();
    await active.evaluate((img: HTMLImageElement) => img.decode());
    expect([await header.boundingBox(), await active.boundingBox()]).toEqual(before);
  } finally {
    release();
  }
});
