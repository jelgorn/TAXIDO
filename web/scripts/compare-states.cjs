const fs = require("fs"),
  path = require("path");
const root = path.resolve(__dirname, "..");
const { chromium } = require(path.join(root, "node_modules/playwright"));
const cases = [
  [
    "registration",
    "467324102408015872",
    "/registracia",
    async (p) => {
      const tab = p.getByRole("tab", { name: "Registrácia" });
      if ((await tab.getAttribute("aria-selected")) !== "true")
        await tab.click();
    },
  ],
  [
    "registration-error",
    "467324102408015872",
    "/registracia",
    async (p) => {
      const tab = p.getByRole("tab", { name: "Registrácia" });
      if ((await tab.getAttribute("aria-selected")) !== "true")
        await tab.click();
      await p.getByRole("textbox", { name: "Meno a priezvisko" }).fill("Test");
      await p
        .getByRole("textbox", { name: "Emailová adresa" })
        .fill("demo@example.test");
      await p.getByRole("textbox", { name: "Heslo", exact: true }).fill("abc");
      await p.getByRole("textbox", { name: "Potvrdenie hesla" }).fill("abc");
      await p.locator(".auth-consent input").check();
      await p.getByRole("button", { name: "Vytvoriť účet" }).click();
    },
  ],
  [
    "payment-cash",
    "467324095969787904",
    "/jazda/potvrdenie",
    async (p) => {
      await p
        .locator(".payment-option")
        .filter({ hasText: "Hotovosť" })
        .click();
      await p.waitForFunction(() =>
        document
          .querySelector(".payment-option.chosen")
          ?.textContent.includes("Hotovosť"),
      );
    },
  ],
  [
    "driver-form",
    "467351612558548992",
    "/pre-vodicov",
    async (p) => {
      await p.getByRole("button", { name: "Mám záujem o spoluprácu" }).click();
      await p.waitForTimeout(400);
    },
  ],
  [
    "help-empty",
    "467351786668318720",
    "/pomoc",
    async (p) =>
      p
        .getByRole("textbox", { name: "Vyhľadať v častých otázkach" })
        .fill("nomatch"),
  ],
  [
    "ride-detail",
    "467351780427173888",
    "/moje-jazdy",
    async (p) =>
      p.getByRole("button", { name: "Detail →", exact: true }).nth(1).click(),
  ],
  [
    "receipt",
    "467351780427173888",
    "/moje-jazdy",
    async (p) => {
      await p
        .getByRole("button", { name: "Detail →", exact: true })
        .nth(1)
        .click();
      await p.getByRole("button", { name: "Zobraziť účtenku" }).click();
    },
  ],
  [
    "contact-message",
    "467351774039261184",
    "/aktivna-jazda",
    async (p) => {
      await p.getByRole("button", { name: "Správa", exact: true }).click();
      await p
        .getByRole("button", { name: "Hneď prídem.", exact: true })
        .click();
    },
  ],
  [
    "account-contact",
    "467351606350987264",
    "/ucet",
    async (p) =>
      p.getByRole("button", { name: "Kontaktné údaje", exact: true }).click(),
  ],
  [
    "cookies-page",
    "467351998065414144",
    "/pravne",
    async (p) =>
      p.getByRole("button", { name: "Cookies", exact: true }).first().click(),
  ],
];
const selectors = [
  "h1",
  "h2",
  ".panel",
  ".auth-form",
  ".auth-fields",
  ".password-rules",
  ".payment-option",
  ".payment-total",
  "#driver-registration",
  ".empty",
  "#ride-detail",
  ".receipt",
  ".contact-actions",
  ".contact-panel",
  ".field",
  ".cookie-information",
];
async function measure(p) {
  await p.bringToFront();
  await p.waitForTimeout(300);
  await p.evaluate(async () => {
    await document.fonts.ready;
    window.scrollTo({ top: 0, behavior: "instant" });
  });
  return p.evaluate(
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
              w: r.width,
              h: r.height,
              font: s.fontFamily,
              size: s.fontSize,
              line: s.lineHeight,
              weight: s.fontWeight,
              background: s.backgroundColor,
              padding: s.padding,
              radius: s.borderRadius,
            };
          }),
        ]),
      ),
    selectors,
  );
}
(async () => {
  const b = await chromium.launch({ channel: "chrome", headless: true });
  const c = await b.newContext();
  await c.addInitScript(() =>
    localStorage.setItem(
      "taxido.privacy-notice.v1",
      JSON.stringify({ version: 1, savedAt: Date.now() }),
    ),
  );
  const results = [];
  let a = await c.newPage(),
    p = await c.newPage();
  for (const [state, id, route, action] of cases)
    for (const width of [1440, 390]) {
      await a.close();
      await p.close();
      a = await c.newPage();
      p = await c.newPage();
      await Promise.all([
        a.setViewportSize({ width, height: 1000 }),
        p.setViewportSize({ width, height: 1000 }),
      ]);
      await Promise.all([
        a.goto("http://127.0.0.1:4174/" + id),
        p.goto("http://127.0.0.1:3001" + route),
      ]);
      await action(a);
      await action(p);
      await Promise.all([a.waitForTimeout(250), p.waitForTimeout(250)]);
      const ref = await measure(a),
        app = await measure(p),
        differences = [];
      for (const sel of selectors) {
        if (ref[sel].length !== app[sel].length) {
          differences.push({ sel, count: [ref[sel].length, app[sel].length] });
          continue;
        }
        for (let i = 0; i < ref[sel].length; i++)
          for (const k of Object.keys(ref[sel][i])) {
            const x = ref[sel][i][k],
              y = app[sel][i][k];
            if (typeof x === "number" ? Math.abs(x - y) > 1 : x !== y)
              differences.push({ sel, i, k, ref: x, app: y });
          }
      }
      results.push({ state, width, differences });
      console.log(
        state,
        width,
        differences.length,
        JSON.stringify(differences.slice(0, 3)),
      );
    }
  fs.writeFileSync(
    path.join(root, "docs/state-comparison.json"),
    JSON.stringify(results, null, 2),
  );
  await b.close();
  if (results.some((result) => result.differences.length)) process.exitCode = 1;
})();
