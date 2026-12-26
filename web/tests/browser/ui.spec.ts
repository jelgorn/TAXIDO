import { test, expect } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
import { expectAlignedProgress } from "../fixtures/progress-geometry";
test.beforeEach(async ({ page }, testInfo) => {
  if (testInfo.title.startsWith("cookie notice")) return;
  await page.addInitScript(() =>
    localStorage.setItem(
      "taxido.privacy-notice.v1",
      JSON.stringify({ version: 1, savedAt: Date.now() }),
    ),
  );
});

test("the 320px landing menu stays inside the header gutters", async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 950 });
  await page.goto("/");
  await page.evaluate(() => document.fonts.ready);
  const header = page.locator("header");
  const toggle = page.getByRole("button", { name: "Menu", exact: true });
  const [menu, shell] = await Promise.all([toggle.boundingBox(), header.boundingBox()]);
  expect(menu!.x).toBeGreaterThanOrEqual(shell!.x);
  expect(menu!.x + menu!.width).toBeLessThanOrEqual(shell!.x + shell!.width);
  expect(menu!.width).toBeGreaterThanOrEqual(44);
  expect(menu!.height).toBeGreaterThanOrEqual(44);
  await toggle.press("Enter");
  await expect(page.getByRole("dialog", { name: "Menu" })).toBeVisible();
});

test("booking headings receive step focus without a box and controls retain keyboard focus", async ({ page }) => {
  await page.goto("/jazda");
  await expect(page.getByRole("heading", { name: "Kam vás odvezieme?", exact: true })).toBeFocused();
  await expect(page.locator(".ride-panel h1")).toHaveCSS("outline-style", "none");

  const next = page.getByRole("button", { name: /Zobraziť jazdy/ });
  await next.focus();
  await page.keyboard.press("Shift+Tab");
  await page.keyboard.press("Tab");
  await expect(next).toBeFocused();
  await expect(next).toHaveCSS("outline-style", "solid");
  await next.press("Enter");
  const selection = page.getByRole("heading", { name: "Vyberte si jazdu", exact: true });
  await expect(page.locator("main h1")).toHaveCount(1);
  await expect(selection).toBeFocused();
  await expect(selection).toHaveCSS("outline-style", "none");
});

test("preview pages omit decorative labels while retaining route and demo context", async ({ page }) => {
  await page.goto("/");
  await expect(page.getByText("Demo režim – bez skutočných platieb.", { exact: true })).toHaveCount(0);
  await expect(page.getByText("Trasy a ceny na úvodnej stránke sú ilustračné.", { exact: false })).toBeVisible();
  await page.goto("/jazda");
  await expect(page.locator(".crumb, .pagehead .eyebrow, .pagehead .pill, .map-label")).toHaveCount(0);
  await expect(page.locator(".map-note")).toContainText("ukážková trasa");
  await expect(page.getByRole("combobox", { name: "Miesto vyzdvihnutia" })).toBeVisible();
});

test("narrow desktop schematic maps keep both stops and their labels in view", async ({ page }) => {
  for (const [width, route] of [[768, "/jazda"], [768, "/aktivna-jazda"], [1440, "/jazda/vyber"]] as const) {
    await page.setViewportSize({ width, height: 950 });
    await page.goto(route);
    await page.evaluate(() => document.fonts.ready);
    const map = page.getByRole("img", { name: /Schematická ukážka trasy/ });
    await expect(map).toBeVisible();
    await expect(map.locator("..")).toHaveCSS("height", "592px");
    const clipped = await map.evaluate(svg => {
      const bounds = svg.parentElement!.getBoundingClientRect();
      const annotations = svg.querySelectorAll('circle[cx="260"], rect[x="580"], text[x="190"], text[x="571"]');
      return [...annotations].flatMap(element => {
        const box = element.getBoundingClientRect();
        return box.width && box.left >= bounds.left && box.right <= bounds.right &&
          box.top >= bounds.top && box.bottom <= bounds.bottom ? [] : [element.outerHTML];
      });
    });
    expect(clipped, `${route} at ${width}px`).toEqual([]);
  }
});

for (const width of [1440, 390]) {
  test(`every route refreshes independently at ${width}px without missing assets, overflow or hydration errors`, async ({
    page,
  }) => {
    const errors: string[] = [];
    page.on("pageerror", (e) => errors.push(e.message));
    page.on("console", (m) => {
      if (m.type() === "error") errors.push(m.text());
    });
    const routes = [
      "/",
      "/jazda",
      "/jazda/vyber",
      "/jazda/potvrdenie",
      "/prihlasenie",
      "/registracia",
      "/overenie-emailu",
      "/obnova-hesla",
      "/nove-heslo",
      "/aktivna-jazda",
      "/moje-jazdy",
      "/moje-jazdy/1",
      "/moje-jazdy/2",
      "/moje-jazdy/3",
      "/ucet",
      "/pre-vodicov",
      "/pomoc",
      "/pravne",
      "/pravne/sukromie",
      "/pravne/cookies",
    ];
    await page.setViewportSize({ width, height: 950 });
    for (const route of routes) {
      const response = await page.goto(route);
      expect(response?.status(), route).toBe(200);
      await expect(page.locator("h1").first()).toBeVisible();
      await page.evaluate(async () => {
        await document.fonts.ready;
      });
      expect(
        await page.evaluate(
          () => document.documentElement.scrollWidth <= innerWidth,
        ),
        route + " overflow",
      ).toBe(true);
      const broken = await page
        .locator("img")
        .evaluateAll((images) =>
          (images as HTMLImageElement[])
            .filter((i) => i.complete && i.naturalWidth === 0)
            .map((i) => i.src),
        );
      expect(broken, route + " missing images").toEqual([]);
    }
    expect(errors).toEqual([]);
  });
}
test("preview preserves route/category across login and history while card checkout remains closed", async ({
  page,
}) => {
  await page.goto("/");
  const header = page.getByRole("banner");
  await expect(header.getByRole("button", { name: "Prihlásiť sa", exact: true })).toBeVisible();
  await header.getByRole("button", { name: "Objednať jazdu", exact: true }).click();
  await expect(page).toHaveURL(/\/jazda$/);
  await page
    .getByRole("combobox", { name: "Miesto vyzdvihnutia" })
    .fill("Nivy centrum");
  await page.getByRole("combobox", { name: "Cieľ cesty" }).fill("Eurovea");
  await page
    .getByRole("button", { name: "Vymeniť miesto vyzdvihnutia a cieľ" })
    .click();
  await expect(
    page.getByRole("combobox", { name: "Miesto vyzdvihnutia" }),
  ).toHaveValue("Eurovea");
  await page.getByRole("button", { name: /Zobraziť jazdy/ }).click();
  await expect(page).toHaveURL(/\/jazda\/vyber$/);
  await page
    .getByRole("button", { name: "Vybrať Business", exact: true })
    .click();
  await page
    .getByRole("button", { name: "Potvrdenie a platba", exact: false })
    .last()
    .click();
  await expect(page).toHaveURL(/\/jazda\/potvrdenie$/);
  await expect(page.getByText("Platba kartou momentálne nie je dostupná.",{exact:false})).toBeVisible();
  await expect(page.getByRole("button", { name: "Pokračovať k platbe", exact:true })).toHaveCount(0);
  await page.locator("header").getByRole("link", { name: "Prihlásiť sa", exact: true }).click();
  await expect(page).toHaveURL(/\/prihlasenie$/);
  await page
    .getByRole("textbox", { name: "Emailová adresa" })
    .fill("demo@example.test");
  await page
    .getByRole("textbox", { name: "Heslo", exact: true })
    .fill("DemoPassword123!");
  await page
    .getByRole("button", { name: "Prihlásiť sa", exact: false })
    .last()
    .click();
  await expect(page).toHaveURL(/\/ucet$/);
  await page.goBack(); await page.goBack();
  await expect(page).toHaveURL(/\/jazda\/potvrdenie$/);
  await expect(page.getByRole("radio")).toHaveCount(0);
  await expect(page.getByText("Platba kartou momentálne nie je dostupná.",{exact:false})).toBeVisible();
  await expect(page.getByRole("button", { name: "Pokračovať k platbe", exact:true })).toHaveCount(0);
  await expect(page.locator(".checkout-vehicle")).toContainText("Business");
  await page
    .getByRole("button", { name: "Upraviť trasu", exact: true })
    .click();
  await expect(page).toHaveURL(/\/jazda$/);
  await expect(
    page.getByRole("combobox", { name: "Miesto vyzdvihnutia" }),
  ).toHaveValue("Eurovea");
  await page.goBack();
  await expect(page).toHaveURL(/\/jazda\/potvrdenie$/);
  await page.goForward();
  await expect(page).toHaveURL(/\/jazda$/);
});
test("registration requirements, password visibility, confirmation, code and Google preview", async ({
  page,
}) => {
  await page.goto("/registracia");
  await page
    .getByRole("textbox", { name: "Emailová adresa" })
    .fill("test@example.test");
  await page.getByRole("button", { name: "Poslať overovací kód" }).click();
  await expect(page).toHaveURL(/overenie-emailu$/);
  await page.getByRole("textbox", { name: "Overovací kód" }).fill("123456");
  await page.getByRole("button", { name: "Overiť email" }).click();
  await page.getByRole("textbox", { name: "Meno a priezvisko" }).fill("Test");
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("abc");
  await page.getByRole("textbox", { name: "Potvrdenie hesla" }).fill("abc");
  await page.locator(".auth-consent input").check();
  await page.getByRole("button", { name: "Vytvoriť účet" }).click();
  await expect(page.locator("#password-error")).toBeVisible();
  await page
    .getByRole("textbox", { name: "Heslo", exact: true })
    .fill("DemoPassword123!");
  await expect(page.locator(".password-rules li.met")).toHaveCount(5);
  await page
    .getByRole("textbox", { name: "Potvrdenie hesla" })
    .fill("different");
  await page.getByRole("button", { name: "Vytvoriť účet" }).click();
  await expect(page.locator("#confirm-error")).toBeVisible();
  await page.getByRole("button", { name: "Zobraziť heslo" }).click();
  await expect(
    page.getByRole("textbox", { name: "Heslo", exact: true }),
  ).toHaveAttribute("type", "text");
  await page
    .getByRole("textbox", { name: "Potvrdenie hesla" })
    .fill("DemoPassword123!");
  await page.getByRole("button", { name: "Vytvoriť účet" }).click();
  await expect(page).toHaveURL(/ucet$/);
  await page.goto("/prihlasenie");
  await page.getByRole("button", { name: "Google", exact: true }).click();
  await expect(page.getByRole("dialog")).toBeVisible();
  await page.getByRole("button", { name: "Zrušiť", exact: true }).click();
  await expect(page.getByRole("dialog")).toHaveCount(0);
  await page.getByRole("button", { name: "Zabudli ste heslo?" }).click();
  await expect(page).toHaveURL(/obnova-hesla$/);
});
test("active ride states, contact composer, cancellation, history detail and receipt", async ({
  page,
}) => {
  await page.goto("/aktivna-jazda");
  await expect(page.locator(".driver-rating")).toContainText("(100 hodnotení)");
  await page
    .getByRole("button", { name: "Zavolať vodičovi", exact: true })
    .click();
  await expect(page.getByText("Žiadny hovor sa nezačal.")).toBeVisible();
  await page.getByRole("button", { name: "Správa", exact: true }).click();
  await expect(
    page.getByRole("textbox", { name: "Vaša správa" }),
  ).toBeFocused();
  await page.getByRole("button", { name: "Hneď prídem.", exact: true }).click();
  await page.getByRole("button", { name: "Zobraziť ukážku správy" }).click();
  await expect(page.getByText("Neodoslané · prototyp")).toBeVisible();
  await page.keyboard.press("Escape");
  await expect(page.locator(".contact-panel")).toHaveCount(0);
  for (const label of ["Vodič je na mieste", "Prebieha jazda", "Ste v cieli"]) {
    await page
      .locator(".trip-progress")
      .getByRole("button", { name: new RegExp(label) })
      .click();
    await expect(
      page.locator('.trip-progress [aria-current="step"]'),
    ).toContainText(label);
  }
  await page.getByRole("button", { name: "Detail a účtenka" }).click();
  await expect(page).toHaveURL(/moje-jazdy\/1$/);
  await page.getByRole("button", { name: "Zobraziť účtenku" }).click();
  await expect(page.locator(".receipt")).toBeVisible();
  const download = page.waitForEvent("download");
  await page.getByRole("button", { name: "Stiahnuť ukážku účtenky" }).click();
  expect((await download).suggestedFilename()).toContain("ukazkova");
  await page.getByRole("button", { name: "Zavrieť detail jazdy" }).click();
  await expect(page).toHaveURL(/moje-jazdy$/);
  await page
    .getByRole("button", { name: "Detail →", exact: true })
    .nth(1)
    .click();
  await expect(page).toHaveURL(/moje-jazdy\/2$/);
  await page.reload();
  await expect(page.locator("#ride-detail")).toContainText("Nivy centrum");
  await page
    .getByRole("button", { name: "Nadchádzajúce", exact: true })
    .click();
  await expect(page.locator(".empty")).toBeVisible();
});

test("trip timeline connectors meet all five circles without touching labels", async ({ page }) => {
  for (const width of [320, 768, 1440]) {
    await page.setViewportSize({ width, height: 900 });
    await page.goto("/aktivna-jazda");
    const timeline = page.locator(".trip-progress");
    for (const step of await timeline.getByRole("button").all()) {
      await step.click();
      await expect(step).toHaveAttribute("aria-current", "step");
      await expectAlignedProgress(timeline, ".trip-node", width <= 760);
    }
  }
});
test("account controls, driver form, help search/support and legal routes", async ({
  page,
}) => {
  await page.goto("/ucet");
  await page
    .getByRole("button", { name: "Kontaktné údaje", exact: true })
    .click();
  await expect(
    page.getByRole("textbox", { name: "Telefónne číslo" }),
  ).toBeVisible();
  await page.getByRole("button", { name: "Nastavenia", exact: true }).click();
  await page.getByRole("button", { name: "Uložiť nastavenia" }).click();
  await expect(page.locator("p.status")).toContainText("Nastavenia");
  await page.goto("/pre-vodicov");
  await page.getByRole("button", { name: "Mám záujem o spoluprácu" }).click();
  await page.getByRole("textbox", { name: "Meno a priezvisko" }).fill("Test");
  await page
    .getByRole("textbox", { name: "Email", exact: true })
    .fill("demo@example.test");
  await page.locator("#driver-registration input[type=checkbox]").check();
  await page.getByRole("button", { name: "Dokončiť ukážku" }).click();
  await expect(page.locator("#driver-registration")).toContainText(
    "Údaje sa neodoslali",
  );
  await page.goto("/pomoc");
  await page
    .getByRole("textbox", { name: "Vyhľadať v častých otázkach" })
    .fill("nomatch");
  await expect(page.locator(".empty")).toBeVisible();
  await page
    .getByRole("textbox", { name: "Vyhľadať v častých otázkach" })
    .fill("");
  await page.getByText("Ako si objednám jazdu?", { exact: true }).click();
  await expect(page.locator("details[open]")).toHaveCount(1);
  // Support is e-mail only: no request form, a mail link and a copyable address.
  await expect(page.locator("main form, main textarea, main select")).toHaveCount(0);
  await expect(page.getByRole("link", { name: "Napísať podpore" })).toHaveAttribute("href", /^mailto:satan\.sebast@gmail\.com\?subject=/);
  await page.context().grantPermissions(["clipboard-read", "clipboard-write"]);
  await page.getByRole("button", { name: "Kopírovať adresu" }).click();
  await expect(page.getByText("Adresa je skopírovaná.")).toBeVisible();
  expect(await page.evaluate(() => navigator.clipboard.readText())).toBe("satan.sebast@gmail.com");
  await page.goto("/pravne");
  await page
    .getByRole("button", { name: "Ochrana osobných údajov", exact: true })
    .click();
  await expect(page).toHaveURL(/pravne\/sukromie$/);
  await page.getByRole("main").getByRole("button", { name: "Cookies", exact: true }).click();
  await expect(page).toHaveURL(/pravne\/cookies$/);
  await expect(page.locator(".cookie-information input")).toHaveCount(0);
});
test("cookie notice is SSR safe, persists, reopens; mobile menu and accessibility basics", async ({
  page,
}) => {
  const errors: string[] = [];
  page.on("pageerror", (e) => errors.push(e.message));
  await page.goto("/");
  await page.evaluate(() =>
    localStorage.removeItem("taxido.privacy-notice.v1"),
  );
  await page.reload();
  await page
    .getByRole("button", { name: "Podrobnosti o cookies", exact: true })
    .click();
  await expect(page.locator(".cookie-expanded")).toBeVisible();
  await page.getByRole("button", { name: "Rozumiem, pokračovať" }).click();
  await page.reload();
  await expect(page.locator(".cookie-notice")).toHaveCount(0);
  await page
    .getByRole("button", { name: "Nastavenia cookies", exact: true })
    .click();
  await expect(page.locator(".cookie-notice")).toBeVisible();
  await page.getByRole("button", { name: "Rozumiem, pokračovať" }).click();
  await page.setViewportSize({ width: 390, height: 844 });
  await page.getByRole("button", { name: "Menu", exact: true }).click();
  await page
    .getByRole("dialog", { name: "Menu" })
    .getByRole("button", { name: "Pre vodičov", exact: true })
    .click();
  await expect(page).toHaveURL(/pre-vodicov$/);
  expect(errors).toEqual([]);
  for (const path of [
    "/",
    "/prihlasenie",
    "/jazda/potvrdenie",
    "/pravne/cookies",
  ]) {
    await page.goto(path);
    const audit = await new AxeBuilder({ page })
      .withTags(["wcag2a", "wcag2aa"])
      .analyze();
    expect(
      audit.violations.filter((v) => v.impact === "critical"),
      path + " critical a11y",
    ).toEqual([]);
  }
});
