import assert from "node:assert/strict";
import { access, readFile } from "node:fs/promises";
import { dirname, resolve, sep } from "node:path";
import { pathToFileURL } from "node:url";
import { chromium } from "@playwright/test";

const pageFile = resolve(process.argv[2]);
const folder = dirname(pageFile);
const manifest = JSON.parse(await readFile(resolve(folder, "manifest.json"), "utf8"));
const baseline = JSON.parse(await readFile(resolve(folder, "candidate-baseline/candidate.json"), "utf8"));
const browser = await chromium.launch({ channel: "chrome" });
try {
  const page = await browser.newPage();
  const errors = [];
  page.on("pageerror", error => errors.push(error.message));
  page.on("request", request => {
    if (!request.url().startsWith("file:")) errors.push("Unexpected external request");
  });
  await page.goto(pathToFileURL(pageFile).href);
  assert.equal(await page.locator("article").count(), manifest.screenshots.length);
  const linkPaths = await page.locator("a[href], link[href], script[src]").evaluateAll(nodes =>
    nodes.map(node => node.getAttribute("href") ?? node.getAttribute("src")));
  const entries = manifest.screenshots.flatMap(row => [row.image, ...(row.comparisons ?? []).map(item => item.image)]).filter(Boolean);
  for (const path of new Set([...entries, ...linkPaths, ...baseline.screenshots.map(name => "candidate-baseline/" + name)])) {
    const absolute = resolve(folder, path);
    assert.ok(absolute.startsWith(folder + sep), "Link outside the extracted gallery");
    await access(absolute);
  }
  const rendered = await page.locator("article img").evaluateAll(async images => {
    await Promise.all(images.map(image => {
      image.loading = "eager";
      return image.decode();
    }));
    return images.filter(image => image.naturalWidth && image.naturalHeight).length;
  });
  assert.equal(rendered, manifest.screenshots.filter(row => row.image).length);
  for (const select of await page.getByRole("combobox").all()) {
    await select.selectOption({ index: 1 });
    const count = await page.locator("article").count();
    assert.ok(count > 0 && count < manifest.screenshots.length);
    await select.selectOption({ index: 0 });
  }
  const comparison = manifest.screenshots.find(row => row.comparisons?.length);
  await (comparison ? page.locator(`[data-entry="${comparison.id}"] button`) : page.locator(".thumb").first()).click();
  const enlarged = page.getByRole("dialog");
  assert.ok(await enlarged.isVisible());
  assert.equal(await enlarged.locator("img").count(), 1 + (comparison?.comparisons.length ?? 0));
  await enlarged.locator("img").evaluateAll(images => Promise.all(images.map(image => image.decode())));
  await page.keyboard.press("Escape");
  assert.ok(!(await enlarged.isVisible()));
  assert.deepEqual(errors, []);
  console.log(`Rendered ${rendered} screenshots from extracted ZIP. Local links, filters and full-size inspection passed.`);
} finally {
  await browser.close();
}
