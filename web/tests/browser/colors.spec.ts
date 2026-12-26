import { expect, test, type Page } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";

type RGB = number[];

const dot = (a: RGB, b: RGB) => a.reduce((sum, channel, index) => sum + channel * b[index], 0);
const luminance = (rgb: RGB) => dot(rgb, [0.2126, 0.7152, 0.0722]);
const rgb = (hex: string) => {
  expect(hex).toMatch(/^#(?:[0-9a-f]{3}|[0-9a-f]{6})$/i);
  const channels = hex.slice(1).match(hex.length === 4 ? /./g : /../g)!;
  return channels.map(channel => parseInt(channel.padEnd(2, channel), 16) / 255);
};
const linear = (values: RGB) => values.map(value => value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4);
const contrast = (foreground: RGB, background: RGB) => {
  const [low, high] = [luminance(foreground), luminance(background)].sort((a, b) => a - b);
  return (high + 0.05) / (low + 0.05);
};

const normalContrast = [
  ["foreground", "background"], ["foreground", "card"], ["foreground", "surface-raised"],
  ["muted-foreground", "background"], ["muted-foreground", "card"], ["muted-foreground", "surface-raised"],
  ["on-brand", "brand"], ["primary-foreground", "primary"], ["primary-foreground", "primary-hover"],
  ["primary-foreground", "primary-pressed"], ["secondary-foreground", "secondary"],
  ["secondary-foreground", "secondary-hover"], ["disabled-foreground", "disabled"],
  ["accent-foreground", "accent"], ["selection-mark-foreground", "selection-mark"],
  ["success", "success-background"], ["warning", "warning-background"], ["error", "error-background"],
  ["info", "info-background"], ["success", "surface-raised"], ["warning", "surface-raised"],
  ["error", "surface-raised"], ["info", "surface-raised"], ["destructive-foreground", "destructive"],
  ["destructive-foreground", "destructive-hover"], ["map-marker", "map-marker-contrast"],
  ...["map-land", "map-road", "map-road-boundary", "map-park", "map-water"].map(role => ["map-label", role]),
];
const graphicalContrast = [
  ...["background", "card", "surface-raised", "secondary-hover"].map(role => ["input", role]),
  ...["background", "card", "surface-raised", "accent"].map(role => ["ring", role]),
  ["selected-indicator", "card"], ["primary", "surface-raised"],
  ["selection-mark-foreground", "selection-mark"], ["input", "surface-raised"],
  ["primary", "card"], ["primary-hover", "card"], ["primary-pressed", "card"],
  ["map-route", "map-route-outline"], ["map-marker", "map-marker-contrast"],
  ...["map-land", "map-road", "map-road-boundary", "map-park", "map-water"].map(role => ["map-route", role]),
];

// Machado, Oliveira and Fernandes (2009), severity 1, applied to linear sRGB.
// https://pubmed.ncbi.nlm.nih.gov/19834201/
const simulations = {
  protanopia: [[0.152286, 1.052583, -0.204868], [0.114503, 0.786281, 0.099216], [-0.003882, -0.048116, 1.051998]],
  deuteranopia: [[0.367322, 0.860646, -0.227968], [0.280085, 0.672501, 0.047413], [-0.011820, 0.042940, 0.968881]],
  tritanopia: [[1.255528, -0.076749, -0.178779], [-0.078411, 0.930809, 0.147602], [0.004733, 0.691367, 0.303900]],
  grayscale: Array.from({ length: 3 }, () => [0.2126, 0.7152, 0.0722]),
};

async function applyThemeClass(page: Page, dark: boolean) {
  // Measure settled styles. The web has no theme switch to exercise.
  await page.addStyleTag({ content: "* { transition: none !important }" });
  await page.evaluate(value => document.documentElement.classList.toggle("dark", value), dark);
}

for (const dark of [false, true]) {
  const theme = dark ? "dark class" : "light";

  test(`${theme} semantic colors meet text and graphical contrast thresholds`, async ({ page }) => {
    await page.goto("/");
    await applyThemeClass(page, dark);
    const diagnostics = [
      ["brand", "background"], ["accent", "card"], ["success", "error"], ["warning", "info"],
      ["primary", "destructive"], ["map-marker", "map-marker-contrast"],
    ];
    const pairs = [...normalContrast, ...graphicalContrast, ...diagnostics];
    const names = [...new Set(pairs.flat())];
    const properties = await page.evaluate(names => {
      const style = getComputedStyle(document.documentElement);
      const context = new OffscreenCanvas(1, 1).getContext("2d")!;
      return Object.fromEntries(names.map(name => {
        const value = style.getPropertyValue(`--${name}`).trim();
        if (!CSS.supports("color", value)) throw new Error(`Invalid CSS color --${name}: ${value}`);
        context.fillStyle = value;
        return [name, context.fillStyle];
      }));
    }, names);
    expect(properties.brand).toBe("#ffd200");
    const color = (name: string) => linear(rgb(properties[name]));
    for (const [cases, minimum] of [[normalContrast, 4.5], [graphicalContrast, 3]] as const) {
      const results = cases.map(([a, b]) => ({ pair: `${a}/${b}`, ratio: contrast(color(a), color(b)) }));
      expect(results.filter(result => result.ratio < minimum), `${minimum}:1 threshold`).toEqual([]);
      console.log(theme, minimum, "minimum", Math.min(...results.map(result => result.ratio)).toFixed(3));
    }

    // The soft focus halo is composited in sRGB over the card. The opaque
    // outline/control border carries the focus contrast by itself.
    const alpha = 0.0627;
    const halo = linear(rgb(properties.ring).map((value, i) => value * alpha + rgb(properties.card)[i] * (1 - alpha)));
    expect(contrast(color("ring"), halo)).toBeGreaterThanOrEqual(3);

    for (const [model, matrix] of Object.entries(simulations)) {
      const simulate = (name: string) => matrix.map(row => Math.min(1, Math.max(0, dot(row, color(name)))));
      const ratio = (a: string, b: string) => +contrast(simulate(a), simulate(b)).toFixed(3);
      expect(ratio("map-route", "map-road"), model).toBeGreaterThanOrEqual(3);
      expect(ratio("map-marker", "map-marker-contrast"), model).toBeGreaterThanOrEqual(3);
      const textBelowTarget = normalContrast.filter(([a, b]) => ratio(a, b) < 4.5).map(([a, b]) => `${a}/${b}`);
      const graphicalBelowTarget = graphicalContrast.filter(([a, b]) => ratio(a, b) < 3).map(([a, b]) => `${a}/${b}`);
      expect(textBelowTarget, model).toEqual([]);
      expect(graphicalBelowTarget, model).toEqual([]);
      console.log(theme, model, JSON.stringify({
        comparisons: Object.fromEntries(diagnostics.map(([a, b]) => [`${a}/${b}`, ratio(a, b)])),
        routeRoad: ratio("map-route", "map-road"),
        textBelowTarget,
        graphicalBelowTarget,
      }));
    }
  });

  test(`${theme} preview renders accessible text and the expected interaction colors`, async ({ page }) => {
    for (const route of ["/", "/jazda", "/jazda/vyber", "/jazda/potvrdenie", "/aktivna-jazda", "/prihlasenie", "/registracia", "/ucet"]) {
      await page.goto(route);
      await applyThemeClass(page, dark);
      const result = await new AxeBuilder({ page }).withRules(["color-contrast"]).analyze();
      expect(result.violations.map(violation => violation.nodes.map(node => node.target)), route).toEqual([]);
    }
    await page.goto("/prihlasenie");
    await applyThemeClass(page, dark);
    const button = page.getByRole("button", { name: "Prihlásiť sa", exact: false }).last();
    // The landing action button is yellow with black text in both themes.
    await expect(button).toHaveCSS("color", "rgb(17, 17, 17)");
    await expect(button).toHaveCSS("background-color", "rgb(255, 210, 0)");
    await button.focus();
    await expect(button).toHaveCSS("outline-color", dark ? "rgb(250, 250, 250)" : "rgb(18, 18, 18)");
    await button.hover();
    await expect(button).toHaveCSS("background-color", "rgb(255, 223, 73)");
    await page.mouse.down();
    await expect(button).toHaveCSS("transform", "matrix(0.96, 0, 0, 0.96, 0, 0)");
    await page.mouse.move(0, 0);
    await page.mouse.up();
    await button.evaluate((element: HTMLButtonElement) => { element.disabled = true; });
    await expect(button).toHaveCSS("opacity", "0.6");
    await expect(button).toHaveCSS("cursor", "default");

    await page.goto("/jazda/vyber");
    await applyThemeClass(page, dark);
    await expect(page.locator(".vehicle-option.chosen")).toHaveCSS("background-color", dark ? "rgb(28, 28, 28)" : "rgb(255, 255, 255)");
    await expect(page.locator('path[stroke="var(--map-route)"]')).toHaveCSS("stroke", dark ? "rgb(245, 245, 245)" : "rgb(17, 17, 17)");
    await page.goto("/jazda");
    await applyThemeClass(page, dark);
    const pickup = page.getByRole("combobox", { name: "Miesto vyzdvihnutia" });
    expect(await pickup.evaluate(input => getComputedStyle(input, "::placeholder").color))
      .toBe(dark ? "rgb(163, 163, 163)" : "rgb(82, 82, 82)");
  });

  test(`${theme} shares progress colors across booking and the ride lifecycle`, async ({ page }) => {
    const surface = dark ? "rgb(28, 28, 28)" : "rgb(255, 255, 255)";
    const ink = dark ? "rgb(255, 210, 0)" : "rgb(17, 17, 17)";
    const check = dark ? "rgb(17, 17, 17)" : "rgb(255, 255, 255)";
    const border = dark ? "rgb(128, 128, 128)" : "rgb(115, 115, 115)";
    const number = dark ? "rgb(163, 163, 163)" : "rgb(82, 82, 82)";

    async function verifyLayout(list: string) {
      for (const width of [320, 390, 430, 768, 1024, 1440, 1920]) {
        await page.setViewportSize({ width, height: 950 });
        const layout = await page.locator(list).evaluate(progress => {
          const bounds = progress.getBoundingClientRect();
          return {
            clipped: [...progress.querySelectorAll("b,.journey-node,.trip-node,.current-tag")].filter(element => {
              const rect = element.getBoundingClientRect();
              return rect.left < bounds.left - 1 || rect.right > bounds.right + 1
                || element.scrollWidth > element.clientWidth + 1;
            }).map(element => element.textContent),
            overflow: document.documentElement.scrollWidth > window.innerWidth,
          };
        });
        expect(layout, `${list} at ${width}px`).toEqual({clipped: [], overflow: false});
      }
    }

    async function verify(list: string, marker: string, current: number) {
      const progress = page.locator(list);
      await expect(progress.locator('[aria-current="step"]')).toHaveCount(1);
      const items = await progress.locator("li").evaluateAll((nodes, marker) => nodes.map(node => {
        const chip = node.querySelector(marker)!;
        const style = getComputedStyle(chip);
        const connector = getComputedStyle(node, "::after");
        return {
          text: chip.textContent?.trim(), current: !!node.querySelector('[aria-current="step"]'),
          bg: style.backgroundColor, fg: style.color, border: style.borderTopColor, width: style.borderTopWidth,
          line: connector.content !== "none" && connector.display !== "none" ? connector.backgroundColor : null,
        };
      }), marker);
      expect(items.length).toBe(list === ".journey-steps" ? 3 : 5);
      for (const [index, item] of items.entries()) {
        expect(item).toMatchObject({
          current: index === current, bg: index < current ? ink : surface,
          fg: index < current ? check : index === current ? ink : number,
          border: index <= current ? ink : border, width: index === current ? "2px" : "1px",
        });
        expect(item.line).toBe(index === items.length - 1 ? null : index < current ? ink : border);
        if (index >= current) expect(item.text).toBe(String(index + 1));
        if (index !== current) {
          const description = list === ".journey-steps"
            ? index < current ? /Dokončené/ : /Nasledujúci krok/
            : index < current ? /Hotovo/ : /Nasleduje/;
          await expect(progress.locator("li button").nth(index)).toHaveAccessibleName(description);
        }
      }
      await expect(progress.locator("ol")).not.toHaveText("");
      await expect(page.getByText(/^Krok [123] z 3$/i)).toHaveCount(0);
    }

    for (const [index, route] of ["/jazda", "/jazda/vyber", "/jazda/potvrdenie"].entries()) {
      await page.goto(route);
      await applyThemeClass(page, dark);
      await verify(".journey-steps", ".journey-node", index);
      await expect(page.locator(".journey-steps li").nth(index)).toContainText("Aktuálny krok");
      await verifyLayout(".journey-steps");
    }
    await page.goto("/aktivna-jazda");
    await applyThemeClass(page, dark);
    await verify(".trip-progress", ".trip-node", 1);
    await verifyLayout(".trip-progress");
    const rideSteps = page.locator(".trip-progress li button");
    for (const current of [0, 2, 3, 4]) {
      await rideSteps.nth(current).click();
      await verify(".trip-progress", ".trip-node", current);
      if (current > 0) await expect(page.locator(".trip-node").first()).toHaveText("✓");
    }
  });

  test(`${theme} keeps vehicle selection neutral and stable across viewport widths`, async ({page}) => {
    await page.goto("/jazda/vyber");
    // The screen moves focus to its heading once it is interactive. An earlier key press would lose the focus ring.
    await expect(page.locator("h1")).toBeFocused();
    await applyThemeClass(page, dark);
    const surface = dark ? "rgb(28, 28, 28)" : "rgb(255, 255, 255)";
    const foreground = dark ? "rgb(250, 250, 250)" : "rgb(17, 17, 17)";
    const border = dark ? "rgb(255, 210, 0)" : "rgb(17, 17, 17)";
    const cards = page.locator(".vehicle-option");
    const geometry = () => cards.evaluateAll(nodes => nodes.map(node => [node, ...node.querySelectorAll("img,.vehicle-top,.vehicle-description,.selection-dot")].map(el => {
      const box = el.getBoundingClientRect();
      return [box.x - node.getBoundingClientRect().x, box.y - node.getBoundingClientRect().y, box.width, box.height];
    })));
    // The step heading takes focus once the page has hydrated; a card pressed earlier loses it again.
    await expect(page.getByRole("heading", { name: "Vyberte si jazdu" })).toBeFocused();
    await page.evaluate(() => document.fonts.ready);
    for (const width of [320, 390, 430, 768, 1024, 1440, 1920]) {
      await page.setViewportSize({width,height:950});
      const initial = await geometry();
      for (const card of await cards.all()) {
        await card.press("Enter");
        await expect(card).toHaveAttribute("aria-pressed", "true");
        await expect(card).toHaveCSS("background-color", surface);
        await expect(card).toHaveCSS("border-top-color", border);
        await expect(card).toHaveCSS("outline-style", "solid");
        await expect(card.locator(".vehicle-amount")).toHaveCSS("color", foreground);
        await expect(card.locator(".vehicle-name")).toHaveCSS("color", foreground);
        const mark = card.locator(".selection-dot");
        await expect(mark).toHaveText("✓");
        await expect(mark).toHaveCSS("background-color", "rgb(255, 210, 0)");
        await expect(mark).toHaveCSS("color", "rgb(17, 17, 17)");
        expect(await geometry(), `${width}px`).toEqual(initial);
      }
      const unselected = cards.filter({hasNot:page.getByText("✓",{exact:true})}).first();
      await expect(unselected).toHaveCSS("background-color", surface);
      expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
    }
  });
}

test("reference yellow has strictly decreasing OKLCH lightness", () => {
  const palette = ["#fffefb", "#ffe9a3", "#ffd200", "#e8bf00", "#d2ac00", "#bc9a00", "#a68800",
    "#917700", "#7d6600", "#695500", "#564500", "#433600", "#322700"];
  // CSS Color 4 linear sRGB to Oklab and polar coordinates.
  const oklch = palette.map(hex => {
    const channels = linear(rgb(hex));
    const lms = [[0.4122214708, 0.5363325363, 0.0514459929], [0.2119034982, 0.6806995451, 0.1073969566],
      [0.0883024619, 0.2817188376, 0.6299787005]].map(row => Math.cbrt(dot(row, channels)));
    const l = dot([0.2104542553, 0.793617785, -0.0040720468], lms);
    const a = dot([1.9779984951, -2.428592205, 0.4505937099], lms);
    const b = dot([0.0259040371, 0.7827717662, -0.808675766], lms);
    return [l, Math.hypot(a, b), (360 + Math.atan2(b, a) * 180 / Math.PI) % 360];
  });
  oklch.slice(1).forEach(([lightness], i) => expect(lightness, palette[i + 1]).toBeLessThan(oklch[i][0]));
  console.log("OKLCH", JSON.stringify(palette.map((hex, i) => [hex, ...oklch[i].map(value => +value.toFixed(5))])));
});
