import {test,expect} from "@playwright/test";
import {mkdirSync} from "node:fs";
import {join} from "node:path";
import AxeBuilder from "@axe-core/playwright";
import {rideParityFixture} from "../fixtures/ride-parity.ts";
const cases=["driver-vehicle","no-ratings","saved-rating","before-rating","active","historical","legacy","my-rides","history"];
for(const width of [320,375,390,768,1280,1440])for(const scenario of cases)test(`RIDE PARITY ${scenario} ${width}px`,async({page},testInfo)=>{
 testInfo.annotations.push({type:"fixture",description:"Synthetic API data; isolated browser fixture; no live providers or production accounts."});
 await page.setViewportSize({width,height:900});const {id,state}=await rideParityFixture(page,scenario);
 const list=["my-rides","history"].includes(scenario);
 await page.goto(list?"/moje-jazdy":`/moje-jazdy/${id}`);
 if(scenario==="history")await page.getByRole("button",{name:"História jázd",exact:true}).click();
 if(list)await expect(page.locator(".rideitem")).toHaveCount(1);
 else{await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();if(scenario!=="legacy")await expect(page.getByText("TEST003",{exact:true})).toBeVisible();}
 if(!list&&!["legacy","active"].includes(scenario)){
  const stars=page.getByRole("radio");await expect(stars).toHaveCount(5);
  const targets=await stars.evaluateAll(nodes=>nodes.map(n=>({x:n.getBoundingClientRect().x,y:n.getBoundingClientRect().y,w:n.getBoundingClientRect().width,h:n.getBoundingClientRect().height})));
  expect(targets.every(t=>t.w>=44&&t.h>=44&&Math.abs(t.y-targets[0].y)<1)).toBe(true);
  expect(targets.every((t,i)=>i===0||t.x>=targets[i-1].x+targets[i-1].w-.5)).toBe(true);
  if(scenario==="saved-rating"){await expect(stars.nth(3)).toBeChecked();for(const star of await stars.all())await expect(star).toBeDisabled();await expect(page.getByRole("button",{name:"Odoslať hodnotenie",exact:true})).toHaveCount(0);}
  else if(scenario==="before-rating"){await stars.nth(3).click();expect(state.posts).toBe(0);await expect(page.getByRole("button",{name:"Odoslať hodnotenie",exact:true})).toBeEnabled();}
  if(scenario==="no-ratings"){await expect(page.getByText("Zatiaľ bez hodnotení",{exact:true})).toBeVisible();await expect(page.locator(".ride-driver-rating")).toHaveCount(0);}
 }
 if(scenario==="legacy"){
  await expect(page.locator(".ride-detail-grid")).toHaveCSS("border-bottom-width","0px");
  await expect(page.locator(".ride-people")).toHaveCount(0);
  await expect(page.getByRole("radio")).toHaveCount(0);
  await expect(page.locator(".ride-stop-list span")).toHaveText(["Miesto nástupu","Cieľ jazdy"]);
  await expect(page.getByRole("button",{name:"Zobraziť mapu jazdy",exact:true})).toHaveCount(0);
 }
 if(scenario==="active")await expect(page.getByRole("radio")).toHaveCount(0);
 if(!list&&scenario!=="legacy"){const parts=await page.locator(".detail-driver,.ride-driver-vehicle").evaluateAll(nodes=>nodes.map(n=>n.getBoundingClientRect().top));expect(Math.abs(parts[0]-parts[1])).toBeLessThan(80);}
 await page.evaluate(()=>document.fonts.ready);
 const capture=process.env.TAXIDO_RIDE_DETAIL_CAPTURE_DIR;
 if(capture && [390,1440].includes(width)){
  mkdirSync(capture,{recursive:true});
  await expect(page.getByText("IZOLOVANÝ TESTOVACÍ FIXTURE",{exact:false})).toHaveCount(0);
  await testInfo.attach("screenshot-fixture-metadata",{body:JSON.stringify({synthetic:true,provider:"mock",scenario,width}),contentType:"application/json"});
  await page.screenshot({path:join(capture,`${scenario}-${width}.png`),fullPage:true});
 }
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true);
 expect((await new AxeBuilder({page}).include("main").analyze()).violations).toEqual([]);
});

test("rating keyboard, hover, explicit confirmation and single flight",async({page})=>{
 const {state,id}=await rideParityFixture(page);await page.goto(`/moje-jazdy/${id}`);const stars=page.getByRole("radio");await expect(stars).toHaveCount(5);
 await expect(page.getByRole("button",{name:"Odoslať hodnotenie",exact:true})).toBeDisabled();await stars.first().focus();await page.keyboard.press("End");await expect(stars.last()).toBeChecked();await page.keyboard.press("ArrowRight");await expect(stars.first()).toBeChecked();await page.keyboard.press("Home");await page.keyboard.press("ArrowRight");await page.keyboard.press("ArrowRight");await expect(stars.nth(2)).toBeFocused();await expect(stars.nth(2)).toBeChecked();
 await stars.nth(3).hover();await expect(page.locator('.ride-rating-stars [data-filled=true]')).toHaveCount(4);await page.getByRole("heading",{name:"Ako hodnotíte vodiča?"}).hover();await expect(page.locator('.ride-rating-stars [data-filled=true]')).toHaveCount(3);expect(state.posts).toBe(0);
 let release!:()=>void;state.pending=new Promise<void>(r=>{release=r;});await page.getByRole("button",{name:"Odoslať hodnotenie",exact:true}).dblclick();await expect.poll(()=>state.posts).toBe(1);for(const star of await stars.all())await expect(star).toBeDisabled();await expect(page.getByRole("button",{name:"Odosielame hodnotenie…",exact:true})).toBeDisabled();release();
 await expect(page.getByRole("heading",{name:"Ďakujeme za hodnotenie"})).toBeVisible();await expect(page.getByText("Vaše hodnotenie: 3 / 5",{exact:true})).toBeVisible();expect(state.posts).toBe(1);
});
test("rating failure retains selection and retries only on explicit confirmation",async({page})=>{
 const {state,id}=await rideParityFixture(page);state.fail=503;await page.goto(`/moje-jazdy/${id}`);await page.getByRole("radio",{name:"4 z 5 hviezdičiek",exact:true}).click();await page.getByRole("button",{name:"Odoslať hodnotenie",exact:true}).click();
 await expect(page.getByText("Hodnotenie sa nepodarilo uložiť. Skúste to znova.",{exact:true})).toBeVisible();await expect(page.getByRole("radio",{name:"4 z 5 hviezdičiek",exact:true})).toBeChecked();expect(state.posts).toBe(1);
 state.fail=0;await page.getByRole("button",{name:"Skúsiť odoslať znova",exact:true}).click();await expect(page.getByText("Vaše hodnotenie: 4 / 5",{exact:true})).toBeVisible();expect(state.posts).toBe(2);
});
test("lost successful rating receipt reconciles the saved value without a duplicate",async({page})=>{
 const {state,id}=await rideParityFixture(page);state.lost=true;await page.goto(`/moje-jazdy/${id}`);await page.getByRole("radio",{name:"5 z 5 hviezdičiek",exact:true}).click();await page.getByRole("button",{name:"Odoslať hodnotenie",exact:true}).click();await expect(page.getByText("Vaše hodnotenie: 5 / 5",{exact:true})).toBeVisible();expect(state.posts).toBe(1);await page.reload();await expect(page.getByText("Vaše hodnotenie: 5 / 5",{exact:true})).toBeVisible();expect(state.posts).toBe(1);
});
test("uncertain outcome preserves selection, blocks POST and recovers through GET",async({page})=>{
 const {state,id}=await rideParityFixture(page);await page.clock.install();await page.goto(`/moje-jazdy/${id}`);await page.getByRole("radio",{name:"4 z 5 hviezdičiek",exact:true}).click();state.lost=true;state.readFailure=true;await page.getByRole("button",{name:"Odoslať hodnotenie",exact:true}).click();
 await expect(page.getByText("Výsledok hodnotenia sa zatiaľ nepodarilo overiť. Obnovte stav jazdy.",{exact:true})).toBeVisible();await expect(page.getByRole("radio",{name:"4 z 5 hviezdičiek",exact:true})).toBeChecked();await expect(page.getByRole("button",{name:"Odoslať hodnotenie",exact:true})).toBeDisabled();expect(state.posts).toBe(1);
 state.readFailure=false;await page.clock.runFor(11000);await page.getByRole("button",{name:"Obnoviť stav",exact:true}).click();await expect(page.getByText("Vaše hodnotenie: 4 / 5",{exact:true})).toBeVisible();expect(state.posts).toBe(1);
});

test("server rating counts have Slovak singular, few and plural labels",async({page})=>{
 const {state,id}=await rideParityFixture(page);
 for(const [count,label] of [[1,"1 hodnotenie"],[2,"2 hodnotenia"],[5,"5 hodnotení"]] as const){
  state.ratingCount=count;await page.goto(`/moje-jazdy/${id}`);await expect(page.locator(".ride-driver-rating small")).toHaveText(label);
 }
});
