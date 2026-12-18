import {test, expect} from "@playwright/test";
import {rideOptionsFixture} from "../fixtures/ride-options";
import {join} from "node:path";
import {fixture} from "../fixtures/route";
const out = process.env.TAXIDO_ROUTE_EVIDENCE;
const after = process.env.TAXIDO_ROUTE_AFTER !== "0";
test.skip(!out, "Explicit route capture");
for (const width of [320,390,768,1440]) for (const dark of [false,true]) test(`route ${width} ${dark}`,async({page})=>{
  const state=await fixture(page,true);
  state.temporaryPlaces=true;
  await page.route("**/public/ride-options", route => route.fulfill({ json: rideOptionsFixture() }));
  await page.setViewportSize({width,height:width < 700 ? 844 : 980});
  if(dark) await page.addInitScript(()=>document.addEventListener("DOMContentLoaded",()=>document.documentElement.classList.add("dark")));
  await page.addInitScript(()=>Object.defineProperty(navigator,"geolocation",{value:{getCurrentPosition:(_ok:unknown,fail:(v:{code:number})=>void)=>fail({code:1})}}));
  const shot=async(name:string)=>{
    await page.evaluate(()=>document.fonts.ready);
    expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
    await page.screenshot({path:`${out}/${after?"after":"before"}-${width}-${dark?"dark":"light"}-${name}.png`,animations:"disabled"});
  };
  await page.goto("/");
  await page.getByRole("button",{name:"Zobraziť ceny"}).waitFor();
  await page.locator("fieldset:enabled").waitFor();
  await shot("home");
  if (after && width <= 768) {
    const form = await page.locator(".live-booking").boundingBox();
    const photo = await page.locator(".hero-image").boundingBox();
    expect(form!.y + form!.height).toBeLessThan(photo!.y);
  }
  await page.goto("/jazda");
  const input=(i:number)=>page.locator("gmp-basic-place-autocomplete").nth(i).getByRole("textbox");
  await input(0).waitFor();
  if(after) {
    for(const field of await page.locator(".address-field").all()){
      const box=await field.boundingBox();
      expect(box?.height).toBeGreaterThanOrEqual(52);
      expect(await field.evaluate(node => getComputedStyle(node,"::before").borderTopWidth)).toBe("1px");
    }
  }
  await shot("fields");
  await input(0).click();
  await shot("dropdown");
  await input(0).fill("Námestie");
  if(after) await expect(page.getByRole("button",{name:"Odstrániť nástup"})).toBeVisible();
  await shot("typing");
  await input(0).fill("long");await input(0).press("Enter");
  await page.locator("gmp-place-address").first().waitFor();
  await shot("selected");
  await page.getByRole("button",{name:"Odstrániť nástup",exact:true}).click();
  await input(0).waitFor();
  await shot("clear");
  await page.getByRole("button",{name:"Moja poloha – nástup",exact:true}).click();
  await expect(page.getByText(/Prístup k polohe ste nepovolili/)).toBeVisible();
  await shot("denied");
  if(after) await input(1).focus();
  await page.getByRole("button",{name:"Cieľ na mape",exact:true}).click();
  await expect(after ? page.locator("dialog:modal") : page.getByRole("dialog")).toBeVisible();
  if(after) expect(await page.locator("dialog:modal").evaluate(node=>node.matches(":modal"))).toBe(true);
  await shot("map");
  if (!after) await page.getByRole("button",{name:"Použiť stred mapy"}).click();
  await page.getByRole("button",{name:"Potvrdiť cieľ",exact:true}).click();
  await input(0).fill("long");await input(0).press("Enter");
  if (!after) await page.getByRole("button",{name:"Zobraziť jazdy",exact:true}).click();
  await page.getByRole("button",{name:"Vybrať Comfort",exact:true}).click();
  await shot("vehicles");
  await page.getByRole("button",{name:"Pokračovať",exact:true}).click();
  await page.locator(".checkout-summary").waitFor();
  await shot("checkout");
  await page.goto("/prihlasenie");
  await page.locator(".auth-submit").waitFor();
  await shot("auth");
});

test("Priebeh výberu trasy – video", async ({ browser, baseURL }, info) => {
  test.skip(!after, "Video of the updated editor");
  test.setTimeout(30000);
  const context = await browser.newContext({ baseURL, viewport: {width:390,height:844}, recordVideo: {dir:info.outputPath("video"),size:{width:390,height:844}} });
  try {
    const page = await context.newPage();
    const video = page.video()!;
    const state = await fixture(page, true);
    state.temporaryPlaces = true;
    await page.route("**/public/ride-options", route => route.fulfill({ json: rideOptionsFixture() }));
    await page.addInitScript(()=>Object.defineProperty(navigator,"geolocation",{value:{getCurrentPosition:(success:PositionCallback)=>success({coords:{latitude:48.31,longitude:17.2,accuracy:10}} as GeolocationPosition)}}));
    const pause = async () => { await page.waitForTimeout(850); };
    const field = (i:number) => page.locator(".address-field").nth(i);
    const input = (i:number) => field(i).getByRole("textbox");
    await page.goto("/");
    await input(0).click();
    await page.locator("gmp-basic-place-autocomplete").first().waitFor();
    await pause();
    await page.getByRole("button",{name:"Moja poloha – nástup",exact:true}).click();
    await expect(field(0).getByText("Poloha zariadenia",{exact:true})).toBeVisible();
    await pause();
    await field(0).getByRole("button",{name:"Odstrániť nástup",exact:true}).click();
    await expect(input(0)).toBeFocused();
    await pause();
    await input(0).pressSequentially("Námestie",{delay:95});
    await page.getByRole("button",{name:"Námestie SNP",exact:true}).waitFor();
    await pause();
    await page.getByRole("button",{name:"Námestie SNP",exact:true}).click();
    await input(1).focus();
    await page.getByRole("button", { name: "Cieľ na mape", exact: true }).click();
    await expect(page.locator("dialog:modal")).toBeVisible();
    await pause();
    await page.getByRole("button", { name: "Potvrdiť cieľ", exact: true }).click();
    await field(1).getByRole("button", { name: "Upraviť – Cieľ cesty" }).click();
    await input(1).fill("destination");await input(1).press("Enter");
    await expect(page.getByRole("button",{name:"Zobraziť ceny"})).toBeEnabled();
    await pause();
    await page.getByRole("button",{name:"Vymeniť miesto vyzdvihnutia a cieľ"}).click();
    await expect(field(0).locator("gmp-place-address")).toHaveText("Eurovea, Bratislava");
    await pause();
    await page.getByRole("button",{name:"Zobraziť ceny"}).click();
    await page.getByRole("button",{name:"Vybrať Comfort",exact:true}).click();
    await pause();
    await page.getByRole("button",{name:"Pokračovať",exact:true}).click();
    await page.locator(".checkout-summary").waitFor();
    await pause();
    await page.close();
    await video.saveAs(join(out!,"vyber-trasy.webm"));
  } finally { await context.close(); }
});
