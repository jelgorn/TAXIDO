import test from "node:test";
import assert from "node:assert/strict";
import { GET } from "../src/app/.well-known/assetlinks.json/route.ts";
import { validResetPassword } from "../src/lib/api/password-policy.ts";

test("reset uses backend UTF-16 length and Java whitespace without extra complexity rules", () => {
  assert.equal(validResetPassword("a".repeat(12)), true);
  assert.equal(validResetPassword("🚕".repeat(64)), true);
  assert.equal(validResetPassword("🚕".repeat(65)), false);
  assert.equal(validResetPassword("\u00a0".repeat(12)), true);
  assert.equal(validResetPassword(" ".repeat(12)), false);
  assert.equal(validResetPassword("\u001c".repeat(12)), false);
});

test("App Links publish no fabricated certificates and only Customer APK associations", async () => {
  const release = process.env.TAXIDO_CUSTOMER_RELEASE_SHA256;
  const debug = process.env.TAXIDO_CUSTOMER_DEBUG_SHA256;
  try {
    delete process.env.TAXIDO_CUSTOMER_RELEASE_SHA256;
    delete process.env.TAXIDO_CUSTOMER_DEBUG_SHA256;
    assert.deepEqual(await GET().json(), []);
    process.env.TAXIDO_CUSTOMER_RELEASE_SHA256 = Array(32).fill("AB").join(":");
    const response = GET();
    const statements = await response.json();
    assert.equal(response.headers.get("cache-control"), "no-store");
    assert.equal(statements[0].target.package_name, "eu.taxido.customer");
    assert.deepEqual(statements[0].relation, ["delegate_permission/common.handle_all_urls"]);
    assert.equal(statements[0].target.sha256_cert_fingerprints.length, 1);
    process.env.TAXIDO_CUSTOMER_DEBUG_SHA256 = "invalid";
    assert.throws(GET, /Invalid Customer/);
  } finally {
    if (release === undefined) delete process.env.TAXIDO_CUSTOMER_RELEASE_SHA256;
    else process.env.TAXIDO_CUSTOMER_RELEASE_SHA256 = release;
    if (debug === undefined) delete process.env.TAXIDO_CUSTOMER_DEBUG_SHA256;
    else process.env.TAXIDO_CUSTOMER_DEBUG_SHA256 = debug;
  }
});
