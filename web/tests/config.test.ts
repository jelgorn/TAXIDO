import test from "node:test";
import assert from "node:assert/strict";
import { backendOrigin } from "../next.config.ts";
const build = "phase-production-build", start = "phase-production-server", dev = "phase-development-server";
const real = { NEXT_PUBLIC_BACKEND_ENABLED: "true", TAXIDO_BACKEND_ORIGIN: "http://127.0.0.1:8081" };
test("production build and start require the explicit real backend and origin",()=>{
  for (const phase of [build,start]) {
    assert.equal(backendOrigin(real,phase).origin,real.TAXIDO_BACKEND_ORIGIN);
    for (const env of [{},{NEXT_PUBLIC_BACKEND_ENABLED:"true"},{...real,NEXT_PUBLIC_BACKEND_ENABLED:"false"}]) assert.throws(()=>backendOrigin(env,phase));
  }
});
test("design preview requires an explicit dev-only opt-in and never builds a production artifact",()=>{
  const preview = { TAXIDO_WEB_PREVIEW:"true", NEXT_PUBLIC_BACKEND_ENABLED:"false" };
  assert.equal(backendOrigin(preview,dev).hostname,"127.0.0.1");
  for (const phase of [build,start]) assert.throws(()=>backendOrigin(preview,phase));
  assert.throws(()=>backendOrigin({NEXT_PUBLIC_BACKEND_ENABLED:"false"},dev));
  assert.throws(()=>backendOrigin({...real,TAXIDO_WEB_PREVIEW:"true"},dev));
});
test("upstream rejects non-origin URLs and embedded credentials",()=>{
  for(const value of ["file:///tmp/test","https://user:placeholder@example.test","https://example.test/api","https://example.test?key=placeholder","https://example.test#test","not a URL"])
    assert.throws(()=>backendOrigin({...real,TAXIDO_BACKEND_ORIGIN:value},build));
});
