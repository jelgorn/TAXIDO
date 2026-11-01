const fs = require("fs"),
  path = require("path");
const root = path.resolve(__dirname, "..");
const { chromium } = require(path.join(root, "node_modules/playwright"));
const cases = [
  ["467300097420574720", "/", 1100],
  ["467323986955612160", "/jazda/vyber", 1350],
  ["467324095969787904", "/jazda/potvrdenie", 1350],
  ["467324102408015872", "/prihlasenie", 1200],
  ["467351774039261184", "/aktivna-jazda", 1250],
  ["467351780427173888", "/moje-jazdy", 1250],
  ["467351606350987264", "/ucet", 1024],
  ["467351786668318720", "/pomoc", 1024],
  ["467351612558548992", "/pre-vodicov", 1024],
  ["467351998065414144", "/pravne", 1250],
];
const selectors = [
  ".shell",
  ".tx .wrap",
  "header",
  "header nav",
  "h1",
  "h2",
  ".pagehead",
  ".panel",
  ".booking",
  ".route-editor",
  ".journey-steps",
  ".auth-form",
  ".auth-image",
  ".vehicle-option",
  ".benefits article",
  ".legal",
  ".map",
  ".tabs",
  ".driver-rating",
  ".route-stops",
];
async function measure(page) {
  await page.evaluate(async () => {
    document.querySelectorAll("img").forEach((img) => (img.loading = "eager"));
    await document.fonts.ready;
    await Promise.all(
      [...document.images].map((img) =>
        img.complete
          ? Promise.resolve()
          : new Promise((r) => {
              img.onload = r;
              img.onerror = r;
            }),
      ),
    );
  });
  return page.evaluate(
    (selectors) =>
      Object.fromEntries(
        selectors.map((selector) => [
          selector,
          [...document.querySelectorAll(selector)].map((el) => {
            const r = el.getBoundingClientRect(),
              s = getComputedStyle(el);
            return {
              x: r.x,
              y: r.y,
              width: r.width,
              height: r.height,
              font: s.fontFamily,
              size: s.fontSize,
              weight: s.fontWeight,
              line: s.lineHeight,
              color: s.color,
              background: s.backgroundColor,
              radius: s.borderRadius,
              padding: s.padding,
              margin: s.margin,
            };
          }),
        ]),
      ),
    selectors,
  );
}
(async () => {
  const browser = await chromium.launch({ channel: "chrome", headless: true });
  const context = await browser.newContext();
  await context.addInitScript(() =>
    localStorage.setItem(
      "taxido.privacy-notice.v1",
      JSON.stringify({ version: 1, savedAt: Date.now() }),
    ),
  );
  const a = await context.newPage(),
    b = await context.newPage();
  const results = [];
  for (const [id, route, height] of cases) {
    for (const width of [1440, 390]) {
      await Promise.all([
        a.setViewportSize({ width, height: width === 390 ? 844 : height }),
        b.setViewportSize({ width, height: width === 390 ? 844 : height }),
      ]);
      await Promise.all([
        a.goto("http://127.0.0.1:4174/" + id),
        b.goto("http://127.0.0.1:3001" + route),
      ]);
      const [ref, app] = await Promise.all([measure(a), measure(b)]);
      const differences = [];
      for (const key of selectors) {
        if (ref[key].length !== app[key].length) {
          differences.push({
            selector: key,
            counts: [ref[key].length, app[key].length],
          });
          continue;
        }
        for (let i = 0; i < ref[key].length; i++) {
          for (const field of Object.keys(ref[key][i])) {
            const x = ref[key][i][field],
              y = app[key][i][field];
            if (typeof x === "number" ? Math.abs(x - y) > 1 : x !== y)
              differences.push({
                selector: key,
                index: i,
                field,
                reference: x,
                app: y,
              });
          }
        }
      }
      results.push({ id, route, width, differences });
      console.log(
        route,
        width,
        "differences",
        differences.length,
        JSON.stringify(differences.slice(0, 5)),
      );
    }
  }
  fs.writeFileSync(
    path.join(root, "docs/visual-comparison.json"),
    JSON.stringify(results, null, 2),
  );
  await browser.close();
  if (results.some((result) => result.differences.length)) process.exitCode = 1;
})();
