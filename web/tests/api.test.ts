import { test } from "node:test";
import assert from "node:assert/strict";
import { SpringClient, ApiError, identityFrom } from "../src/lib/api/client.ts";
const me = {
  accountId: "11111111-1111-4111-8111-111111111111",
  email: "test@example.test",
  roles: ["CUSTOMER"],
};
const json = (value: unknown, status = 200) =>
  new Response(JSON.stringify(value), {
    status,
    headers: { "Content-Type": "application/json" },
  });
test("web login uses server CSRF metadata/cookie, exact 204 and verified identity; no bearer transport", async () => {
  const calls: { path: string; init: RequestInit }[] = [];
  const client = new SpringClient({
    cookie: () => "TAXIDO_DEV_XSRF_TOKEN=csrf-token",
    fetch: async (input, init) => {
      const path = String(input);
      calls.push({ path, init: init ?? {} });
      if (path.endsWith("/csrf"))
        return json({
          headerName: "X-XSRF-TOKEN",
          cookieName: "TAXIDO_DEV_XSRF_TOKEN",
        });
      if (path.endsWith("/login")) return new Response(null, { status: 204 });
      return json(me);
    },
  });
  assert.deepEqual(
    await client.login("test@example.test", "ValidPassword123!"),
    me,
  );
  assert.deepEqual(
    calls.map((c) => c.path),
    [
      "/api/v1/web/auth/csrf",
      "/api/v1/web/auth/login",
      "/api/v1/web/auth/csrf",
      "/api/v1/web/auth/me",
    ],
  );
  const login = calls[1].init;
  assert.equal(login.credentials, "same-origin");
  assert.equal(login.cache, "no-store");
  assert.equal(
    (login.headers as Record<string, string>)["X-XSRF-TOKEN"],
    "csrf-token",
  );
  assert.equal(
    (login.headers as Record<string, string>).Authorization,
    undefined,
  );
});
test("missing or duplicate CSRF cookies prevent mutation; server HTML is not reflected", async () => {
  for (const cookie of ["", "X=one; X=two"]) {
    let posts = 0;
    const client = new SpringClient({
      cookie: () => cookie,
      fetch: async (_input, init) => {
        if (init?.method === "POST") posts++;
        return json({ headerName: "X-XSRF-TOKEN", cookieName: "X" });
      },
    });
    await assert.rejects(
      () => client.login("a@b.test", "password"),
      (e: unknown) =>
        e instanceof ApiError && e.code === "CSRF_COOKIE_UNAVAILABLE",
    );
    assert.equal(posts, 0);
  }
});
test("200 token JSON is not a successful cookie login", async () => {
  const client = new SpringClient({
    cookie: () => "X=token",
    fetch: async (input) =>
      String(input).endsWith("/csrf")
        ? json({ headerName: "X-XSRF-TOKEN", cookieName: "X" })
        : json({ accessToken: "forbidden" }),
  });
  await assert.rejects(() => client.login("a@b.test", "password"), ApiError);
});
test("mutations are never replayed after 401/403/network failure", async () => {
  for (const status of [401, 403, 0]) {
    let mutations = 0;
    const client = new SpringClient({
      cookie: () => "X=token",
      fetch: async (input) => {
        if (String(input).endsWith("/csrf"))
          return json({ headerName: "X-XSRF-TOKEN", cookieName: "X" });
        mutations++;
        if (!status) throw Error("offline");
        return json({ code: "DENIED" }, status);
      },
    });
    await assert.rejects(() => client.login("a@b.test", "password"), ApiError);
    assert.equal(mutations, 1);
  }
});
test("concurrent explicit refresh shares one rotation; invalid identity roles rejected", async () => {
  let rotations = 0;
  const client = new SpringClient({
    cookie: () => "X=token",
    fetch: async (input) => {
      const p = String(input);
      if (p.endsWith("/csrf"))
        return json({ headerName: "X-XSRF-TOKEN", cookieName: "X" });
      if (p.endsWith("/refresh")) {
        rotations++;
        await new Promise((r) => setTimeout(r, 5));
        return new Response(null, { status: 204 });
      }
      return json(me);
    },
  });
  await Promise.all([client.refresh(), client.refresh()]);
  assert.equal(rotations, 1);
  assert.throws(() => identityFrom({ ...me, roles: ["ROOT"] }), ApiError);
});
test("registration/verification/reset contracts preserve exact payloads and statuses", async () => {
  const calls: { path: string; body: unknown }[] = [];
  const client = new SpringClient({
    cookie: () => "X=token",
    fetch: async (input, init) => {
      const p = String(input);
      if (p.endsWith("/csrf"))
        return json({ headerName: "X-XSRF-TOKEN", cookieName: "X" });
      calls.push({
        path: p,
        body: init?.body ? JSON.parse(String(init.body)) : null,
      });
      if (p.endsWith("/auth/registration")) return json({ registrationToken: "r".repeat(43), expiresAt: "2099-01-01T00:00:00Z" }, 202);
      if (p.endsWith("/verify")) return json({ completionToken: "c".repeat(43), expiresAt: "2099-01-01T00:00:00Z" });
      if (p.endsWith("/me")) return json(me);
      return ["/resend", "/request"].some((s) => p.endsWith(s))
        ? json({ message: "accepted" }, 202)
        : new Response(null, { status: 204 });
    },
  });
  const registration = await client.startRegistration("a@b.test");
  await client.resendCode(registration);
  const completionToken = await client.verifyEmail(registration, "123456");
  await client.login("a@b.test", "ValidPassword123!", undefined, { registrationToken: registration.registrationToken, completionToken });
  await client.requestPasswordReset("a@b.test");
  await client.confirmPasswordReset("a".repeat(43), "ValidPassword123!");
  const registrationToken = "r".repeat(43);
  assert.deepEqual(calls.filter((call) => call.path.includes("/registration")), [
    { path: "/api/v1/auth/registration", body: { email: "a@b.test" } },
    { path: "/api/v1/auth/registration/resend", body: { registrationToken, email: "a@b.test" } },
    { path: "/api/v1/auth/registration/verify", body: { registrationToken, email: "a@b.test", code: "123456" } },
    { path: "/api/v1/web/auth/registration/complete", body: { registrationToken, completionToken: "c".repeat(43), email: "a@b.test", password: "ValidPassword123!" } },
  ]);
  await assert.rejects(
    () => client.confirmPasswordReset("invalid", "ValidPassword123!"),
    ApiError,
  );
});
test("Google flow rejects off-origin authorization URLs", async () => {
  const client = new SpringClient({
    cookie: () => "X=token",
    fetch: async (input) => {
      const p = String(input);
      return p.endsWith("/csrf")
        ? json({ headerName: "X-XSRF-TOKEN", cookieName: "X" })
        : p.endsWith("/google")
          ? json({ enabled: true })
          : json({ authorizationUrl: "https://evil.invalid/" });
    },
  });
  await assert.rejects(
    () => client.beginGoogle(),
    (e: unknown) =>
      e instanceof ApiError && e.code === "INVALID_AUTHORIZATION_URL",
  );
});
