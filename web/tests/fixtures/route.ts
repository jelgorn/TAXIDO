import { readFileSync } from "node:fs";
import { test, type Page } from "@playwright/test";
const script = readFileSync(new URL("../fixtures/google-provider.js", import.meta.url), "utf8");
const account = "11111111-1111-4111-8111-111111111111";
export async function fixture(page: Page, enabled = false) {
  const origin = new URL(test.info().project.use.baseURL!).origin;
  const state = { enabled, temporaryPlaces: false, invalid: false, bootstrapFailure: false, bootstrap: 0, configs: 0, external: [] as string[], mutations: [] as string[], account, logged: true };
  await page.addInitScript(() => localStorage.setItem("taxido.privacy-notice.v1", JSON.stringify({ version: 1, savedAt: Date.now() })));
  await page.route("**/*", async route => {
    const req = route.request(), url = new URL(req.url());
    if (url.hostname === "maps.googleapis.com" && url.pathname === "/maps/api/js") { state.bootstrap++; return state.bootstrapFailure ? route.abort("failed") : route.fulfill({ contentType: "text/javascript", body: script }); }
    if (url.origin !== origin) { state.external.push(url.origin + url.pathname); return route.abort("blockedbyclient"); }
    if (url.pathname === "/map-config.json") { state.configs++; return route.fulfill({ json: { enabled: state.enabled, temporaryPlaces: state.temporaryPlaces, provider: "google", browserApiKey: "synthetic-browser-key-for-tests", mapId: state.invalid ? "" : "1234567890abcdef", language: "sk", region: "SK" } }); }
    if (url.pathname.startsWith("/api/v1/")) {
      if (["POST", "PATCH"].includes(req.method())) state.mutations.push(url.pathname);
      if (url.pathname.endsWith("/csrf")) return route.fulfill({ json: { headerName: "X-XSRF-TOKEN", cookieName: "TAXIDO_DEV_XSRF_TOKEN" }, headers: { "Set-Cookie": "TAXIDO_DEV_XSRF_TOKEN=csrf; Path=/" } });
      if (url.pathname === "/api/v1/web/auth/me") return route.fulfill({ status: state.logged ? 200 : 401, json: state.logged ? { accountId: state.account, email: "route@example.test", roles: ["CUSTOMER"] } : { code: "ANONYMOUS" } });
      if (url.pathname.endsWith("/refresh")) return route.fulfill({ status: state.logged ? 204 : 401 });
      return route.fulfill({ status: 404, json: { code: "UNEXPECTED_ENDPOINT" } });
    }
    return route.continue();
  });
  return state;
}
