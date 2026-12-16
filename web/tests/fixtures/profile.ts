import { expect, type Page, type Route } from "@playwright/test";
export const accountId = "11111111-1111-4111-8111-111111111111";
export const profile = { accountId, customerId: "22222222-2222-4222-8222-222222222222", firstName: "Ján", lastName: "Novák", phoneNumber: "+421900123456", preferredLanguage: "sk", createdAt: "2026-11-01T12:00:00Z", updatedAt: "2026-11-01T12:00:00Z" };
export async function fixture(page: Page, initial: typeof profile | null = profile) {
  const state = { profile: initial, accountId, roles: ["CUSTOMER"], reads: 0, writes: [] as { method: string; body: Record<string, string> }[], fail: 0, uncertain: false,
    pending: null as Route | null, hold: "", refreshes: 0, expire: false, authFail: 0 };
  await page.addInitScript(() => localStorage.setItem("taxido.privacy-notice.v1", JSON.stringify({ version: 1, savedAt: Date.now() })));
  await page.route("**/api/v1/**", async (route) => {
    const req = route.request(), path = new URL(req.url()).pathname;
    if (path.endsWith("/csrf")) return route.fulfill({ json: { headerName: "X-XSRF-TOKEN", cookieName: "X" }, headers: { "Set-Cookie": "X=csrf; Path=/; SameSite=Lax" } });
    if (path === "/api/v1/web/auth/me") return state.authFail
      ? route.fulfill({ status: state.authFail, json: { code: "UNAVAILABLE" } })
      : route.fulfill({ json: { accountId: state.accountId, email: "profile@example.test", roles: state.roles } });
    if (path.endsWith("/refresh")) { state.refreshes++; return route.fulfill({ status: 204 }); }
    if (path !== "/api/v1/customers/me") return route.fulfill({ status: 204 });
    if (req.method() === "GET") {
      state.reads++;
      if (state.hold === "GET") { state.pending = route; return; }
      if (state.expire) { state.expire = false; return route.fulfill({ status: 401, json: { code: "EXPIRED" } }); }
      if (state.fail) return route.fulfill({ status: state.fail, json: { code: "UNAVAILABLE" } });
      return state.profile ? route.fulfill({ json: state.profile }) : route.fulfill({ status: 404, json: { code: "CUSTOMER_NOT_FOUND" } });
    }
    expect(req.headers()["x-xsrf-token"]).toBe("csrf"); expect(req.headers().authorization).toBeUndefined();
    const body = req.postDataJSON(); state.writes.push({ method: req.method(), body });
    if (state.hold === "PATCH") { state.pending = route; return; }
    if (state.fail) return route.fulfill({ status: state.fail, json: { code: "CSRF_INVALID" } });
    state.profile = { ...profile, ...state.profile, ...body };
    if (state.uncertain) return route.abort("failed");
    return route.fulfill({ status: req.method() === "POST" ? 201 : 200, json: state.profile });
  });
  return state;
}
