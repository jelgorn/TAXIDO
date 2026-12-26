import { test } from "node:test";
import assert from "node:assert/strict";
import { connectSession, session, WebSession } from "../src/lib/api/session.ts";
import { ApiError, SpringClient, spring } from "../src/lib/api/client.ts";
const identity = { accountId: "11111111-1111-4111-8111-111111111111", email: "one@example.test", roles: ["CUSTOMER" as const] };
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
}
const transport = () => ({ restore: async () => identity, login: async () => identity,
  logout: async () => {}, refresh: async () => identity, get: async () => ({}) });
test("slow restore cannot resurrect an account after logout", async () => {
  const old = deferred<typeof identity>();
  const owner = new WebSession({ ...transport(), restore: () => old.promise });
  const restoring = owner.restore();
  await owner.logout(); old.resolve(identity); await restoring;
  assert.equal(owner.snapshot().status, "anonymous");
  assert.equal(owner.snapshot().identity, null);
});
test("old login cannot overwrite an explicit account switch", async () => {
  const old = deferred<typeof identity>(); let count = 0;
  const second = { ...identity, email: "two@example.test" };
  const owner = new WebSession({ ...transport(), login: () => ++count === 1 ? old.promise : Promise.resolve(second) });
  const first = owner.login("one", "password");
  const rejected = assert.rejects(first, ApiError);
  await owner.login("two", "password"); old.resolve(identity); await rejected;
  assert.equal(owner.snapshot().identity?.email, second.email);
});
test("refresh is coordinated, bounded; revoked session loses identity", async () => {
  let rotations = 0;
  const pending = deferred<typeof identity>();
  const owner = new WebSession({ ...transport(), refresh: () => { rotations++; return pending.promise; } });
  await owner.restore();
  const a = owner.refresh(), b = owner.refresh(); pending.resolve(identity);
  await Promise.all([a, b]); assert.equal(rotations, 1);
  const revoked = new WebSession({ ...transport(), refresh: async () => { throw new ApiError(401, "REVOKED"); } });
  await revoked.refresh(); assert.equal(revoked.snapshot().status, "expired");
  assert.equal(revoked.snapshot().identity, null);
});
test("uncertain logout blocks restoration and supports explicit retry", async () => {
  let attempts = 0, reads = 0;
  const owner = new WebSession({ ...transport(), restore: async () => { reads++; return identity; }, logout: async () => { if (++attempts === 1) throw new ApiError(0, "NETWORK_UNAVAILABLE"); } });
  await owner.restore(); await assert.rejects(owner.logout()); await owner.restore();
  assert.equal(owner.snapshot().status, "unavailable"); assert.equal(reads, 1);
  await owner.logout(); assert.equal(owner.snapshot().status, "anonymous");
});
test("cross-tab invalidation removes identity and rejects delayed private GET", async () => {
  const pending = deferred<object>();
  const owner = new WebSession({ ...transport(), get: () => pending.promise });
  await owner.restore(); const read = owner.get("/api/v1/customers/me");
  const rejected = assert.rejects(read, ApiError);
  owner.external("logout"); pending.resolve({ private: true }); await rejected;
  assert.equal(owner.snapshot().identity, null);
  await owner.restore(); assert.equal(owner.snapshot().status, "anonymous");
});
test("safe read retries once after 401; outage never becomes authenticated", async () => {
  let reads = 0, refreshes = 0;
  const owner = new WebSession({ ...transport(), get: async () => { reads++; throw new ApiError(401, "EXPIRED"); }, refresh: async () => { refreshes++; return identity; } });
  await owner.restore(); await assert.rejects(owner.get("/api/v1/customers/me"));
  assert.equal(reads, 2); assert.equal(refreshes, 1);
  assert.equal(owner.snapshot().status, "expired"); assert.equal(owner.snapshot().identity, null);
  const down = new WebSession({ ...transport(), restore: async () => { throw new ApiError(0, "NETWORK_UNAVAILABLE"); } });
  await down.restore(); assert.equal(down.snapshot().status, "unavailable");
});

for (const timing of ["during", "after"] as const) test("concurrent GET 401s share recovery " + timing + " rotation", async () => {
  const rotated = deferred<typeof identity>();
  const started = deferred<void>();
  let rejectOld!: (error: ApiError) => void;
  const old = new Promise<never>((_, reject) => { rejectOld = reject; });
  let reads = 0, rotations = 0;
  const owner = new WebSession({ ...transport(),
    get: async (path) => {
      reads++;
      if (reads === 1) return old;
      if (reads === 2) throw new ApiError(401, "EXPIRED");
      return path;
    },
    refresh: () => { rotations++; started.resolve(); return rotated.promise; },
  });
  await owner.restore();
  const generation = owner.snapshot().generation;
  const first = owner.get("/api/v1/bookings");
  const second = owner.get("/api/v1/customers/me");
  await started.promise;
  if (timing === "during") rejectOld(new ApiError(401, "EXPIRED"));
  rotated.resolve(identity);
  assert.equal(await second, "/api/v1/customers/me");
  if (timing === "after") rejectOld(new ApiError(401, "EXPIRED"));
  assert.equal(await first, "/api/v1/bookings");
  assert.equal(rotations, 1); assert.equal(reads, 4);
  assert.equal(owner.snapshot().generation, generation);
});

for (const status of [0, 503]) test("refresh failure " + status + " suspends private reads without expiring the identity epoch", async () => {
  let reads = 0;
  const owner = new WebSession({ ...transport(),
    get: async () => { if (++reads === 1) throw new ApiError(401, "EXPIRED"); return {}; },
    refresh: async () => { throw new ApiError(status, "DOWN"); },
  });
  await owner.restore(); const generation = owner.snapshot().generation;
  await assert.rejects(owner.get("/api/v1/bookings"), { code: "SESSION_UNAVAILABLE" });
  assert.equal(owner.snapshot().status, "unavailable");
  assert.equal(owner.snapshot().identity, null);
  await assert.rejects(owner.get("/api/v1/bookings")); assert.equal(reads, 1);
  await owner.restore(); assert.equal(owner.snapshot().generation, generation);
  assert.deepEqual(await owner.get("/api/v1/bookings"), {});
});

for (const boundary of ["logout", "account switch"] as const) test("stale refresh and GET cannot cross " + boundary, async () => {
  const rotated = deferred<typeof identity>(), started = deferred<void>(), get = deferred<object>();
  const second = { ...identity, accountId: "22222222-2222-4222-8222-222222222222" };
  let reads = 0;
  const owner = new WebSession({ ...transport(), login: async () => second,
    get: async () => { if (++reads === 1) return get.promise; throw new ApiError(401, "EXPIRED"); },
    refresh: () => { started.resolve(); return rotated.promise; },
  });
  await owner.restore();
  const oldGet = assert.rejects(owner.get("/api/v1/bookings"), { code: "STALE_SESSION" });
  const recoveringGet = assert.rejects(owner.get("/api/v1/customers/me"), { code: "STALE_SESSION" });
  await started.promise;
  if (boundary === "logout") await owner.logout();
  else await owner.login("two", "password");
  const expected = owner.snapshot();
  rotated.resolve(identity); get.resolve({ private: true });
  await Promise.all([oldGet, recoveringGet]);
  assert.strictEqual(owner.snapshot(), expected); assert.equal(reads, 2);
});

test("focus during login cannot validate a previous cookie identity", async () => {
  const pending = deferred<typeof identity>();
  let verifies = 0;
  const owner = new WebSession({ ...transport(), login: () => pending.promise, restore: async () => { verifies++; return identity; } });
  const login = owner.login("one", "password");
  await owner.restore(); assert.equal(verifies, 0); assert.equal(owner.snapshot().status, "loading");
  pending.resolve(identity); await login;
  assert.equal(owner.snapshot().status, "authenticated");
});

test("focus, online and manual retry share one flight and respect Retry-After", async t => {
  t.mock.timers.enable({ apis: ["Date"], now: 10000 });
  const wait = deferred<typeof identity>(), started = deferred<void>();
  let verifies = 0;
  const limited = new ApiError(429, "RATE_LIMITED"); limited.retryAfterMs = 2000;
  const owner = new WebSession({ ...transport(), restore: async () => {
    verifies++;
    if (verifies === 2) throw limited;
    if (verifies === 3) { started.resolve(); return wait.promise; }
    return identity;
  } });
  await owner.restore();
  const generation = owner.snapshot().generation;
  await owner.restore();
  assert.equal(owner.snapshot().status, "unavailable");
  await Promise.all([owner.restore(), owner.retryUnavailable(), owner.retryUnavailable()]);
  assert.equal(verifies, 2);
  t.mock.timers.tick(2000);
  const a = owner.retryUnavailable(), b = owner.restore(), c = owner.retryUnavailable();
  await started.promise;
  assert.equal(verifies, 3);
  assert.strictEqual(a, b); assert.strictEqual(b, c);
  wait.resolve(identity); await Promise.all([a, b, c]);
  assert.equal(owner.snapshot().generation, generation);
  assert.equal(owner.snapshot().status, "authenticated");
});

test("online cannot restore after a revoked refresh or uncertain logout", async () => {
  const revoked = new WebSession({ ...transport(), refresh: async () => { throw new ApiError(401, "REVOKED"); } });
  await revoked.restore(); await revoked.refresh();
  await revoked.retryUnavailable(); await revoked.restore();
  assert.equal(revoked.snapshot().status, "expired");
  const logout = new WebSession({ ...transport(), logout: async () => { throw new ApiError(0, "OFFLINE"); } });
  await logout.restore(); await assert.rejects(logout.logout());
  assert.equal(logout.canRetryLogout(), true);
  await logout.retryUnavailable();
  assert.equal(logout.snapshot().identity, null);
  assert.equal(logout.snapshot().status, "unavailable");
});

test("online joins pending recovery, bounds bursts during outage and removes handlers on disconnect", async t => {
  const surface = new EventTarget();
  const previousWindow = Object.getOwnPropertyDescriptor(globalThis, "window");
  Object.defineProperty(globalThis, "window", { value: surface, configurable: true });
  const started = deferred<void>(), wait = deferred<typeof identity>();
  let verifies = 0, requests = 0;
  t.mock.method(spring, "restore", async () => {
    if (++verifies === 1) return identity;
    if (verifies === 2) { started.resolve(); return wait.promise; }
    throw new ApiError(503, "DOWN");
  });
  t.mock.method(spring, "get", async () => {
    if (++requests === 1) throw new ApiError(401, "EXPIRED");
    return {};
  });
  const recovering = deferred<void>(), refresh = deferred<typeof identity>();
  t.mock.method(spring, "refresh", () => { recovering.resolve(); return refresh.promise; });
  const disconnect = connectSession();
  try {
    await session.restore();
    const read = session.get("/api/v1/bookings");
    await recovering.promise;
    surface.dispatchEvent(new Event("online"));
    assert.equal(verifies, 1);
    refresh.resolve(identity); await read;
    surface.dispatchEvent(new Event("focus"));
    await started.promise;
    surface.dispatchEvent(new Event("online"));
    wait.resolve(identity); await session.restore();
    assert.equal(verifies, 2);
    await session.restore();
    for(let i=0;i<5;i++) surface.dispatchEvent(new Event("online"));
    await session.retryUnavailable();
    assert.equal(verifies, 4);
    assert.equal(session.snapshot().status,"unavailable");
  } finally {
    disconnect();
    surface.dispatchEvent(new Event("online"));
    surface.dispatchEvent(new Event("focus"));
    if (previousWindow) Object.defineProperty(globalThis,"window",previousWindow);
    else Reflect.deleteProperty(globalThis,"window");
  }
  await new Promise(setImmediate);
  assert.equal(verifies,4);
});

for (const boundary of ["logout","changed"] as const) test("queued refresh respects cross-tab "+boundary, async () => {
  const hold = deferred<void>(), acquired = deferred<void>();
  let competing!: Promise<unknown>, refreshes = 0;
  let active = identity;
  const client = new SpringClient({ cookie: () => "X=fixture", fetch: async input => {
    const path = String(input);
    if (path.endsWith("/me")) return Response.json(active);
    if (path.endsWith("/csrf")) return Response.json({headerName:"X-XSRF-TOKEN",cookieName:"X"});
    if (path.endsWith("/refresh")) { refreshes++; return new Response(null,{status:204}); }
    competing = navigator.locks.request("taxido:web-session", async () => {
      acquired.resolve(); await hold.promise;
    });
    return Response.json({code:"EXPIRED"},{status:401});
  } });
  const owner = new WebSession(client); await owner.restore();
  const read = assert.rejects(owner.get("/api/v1/bookings"),{code:"STALE_SESSION"});
  try {
    await acquired.promise;
    await new Promise(setImmediate);
    active = { ...identity, accountId:"22222222-2222-4222-8222-222222222222" };
    owner.external(boundary);
  } finally {hold.resolve();}
  await competing; await read; await owner.restore();
  assert.equal(refreshes,0);
  assert.equal(owner.snapshot().identity?.accountId,boundary==="logout"?undefined:active.accountId);
});

const attemptKey="taxido.web-refresh-attempt.v1";
test("a lost refresh response is repeated with the same secret, also after a reload, and a rejected one is dropped",async t=>{
  const store=new Map<string,string>();
  Object.defineProperty(globalThis,"window",{configurable:true,value:{localStorage:{
    getItem:(key:string)=>store.get(key)??null,
    setItem:(key:string,value:string)=>{store.set(key,value);},
    removeItem:(key:string)=>{store.delete(key);},
  }}});
  t.after(()=>{Reflect.deleteProperty(globalThis,"window");});
  const secrets:string[]=[];
  let outcome:"lost"|"unavailable"|"accepted"|"rejected"="lost", expired=true;
  const page=()=>new WebSession(new SpringClient({cookie:()=>"X=fixture",fetch:async(input,init)=>{
    const path=String(input);
    if(path.endsWith("/me"))return Response.json(identity);
    if(path.endsWith("/csrf"))return Response.json({headerName:"X-XSRF-TOKEN",cookieName:"X"});
    if(path.endsWith("/refresh")){
      const secret=new Headers(init?.headers).get("X-Refresh-Attempt")??"";
      secrets.push(secret);
      assert.equal(store.get(attemptKey),secret,"the secret must survive a reload before the request leaves");
      if(outcome==="lost")throw new TypeError("response lost");
      if(outcome==="unavailable")return Response.json({code:"AUTHENTICATION_UNAVAILABLE"},{status:503});
      if(outcome==="rejected")return Response.json({code:"INVALID_REFRESH"},{status:401});
      expired=false;return new Response(null,{status:204});
    }
    return expired?Response.json({code:"UNAUTHENTICATED"},{status:401}):Response.json({items:[]});
  }}));
  const read=async()=>{const owner=page();await owner.restore();const value=await owner.get("/api/v1/bookings").catch(()=>null);return{owner,value};};
  assert.equal((await read()).owner.snapshot().status,"unavailable");
  outcome="unavailable";assert.equal((await read()).owner.snapshot().status,"unavailable");
  outcome="accepted";assert.deepEqual((await read()).value,{items:[]});
  assert.match(secrets[0],/^[A-Za-z0-9_-]{43}$/);
  assert.deepEqual(secrets,[secrets[0],secrets[0],secrets[0]]);
  assert.equal(store.has(attemptKey),false);
  expired=true;outcome="rejected";
  assert.equal((await read()).owner.snapshot().status,"expired");
  assert.notEqual(secrets[3],secrets[0]);assert.equal(store.has(attemptKey),false);
});

for(const boundary of ["lost response","failed write","invalid identity","account changes"] as const) {
  test("confirmed rotation keeps its marker and server authority separate during "+boundary,async t=>{
    const old="11111111-2222-4333-8444-555555555555";
    let marker=boundary==="failed write"?"invalid-marker":old, writes=0, refreshes=0, reads=0;
    const started=deferred<void>(), release=deferred<void>();
    Object.defineProperty(globalThis,"window",{configurable:true,value:{localStorage:{
      getItem:(key:string)=>key===attemptKey?null:marker,
      setItem:(key:string,value:string)=>{if(key===attemptKey)return;writes++;if(boundary==="failed write")throw new Error("storage");marker=value;},
      removeItem:()=>{},
    }}});
    t.after(()=>{Reflect.deleteProperty(globalThis,"window");});
    const other={...identity,accountId:"22222222-2222-4222-8222-222222222222"};
    const client=new SpringClient({cookie:()=>"X=fixture",fetch:async input=>{
      const path=String(input);
      if(path.endsWith("/me")){
        if(refreshes && boundary==="invalid identity")return Response.json({code:"UNAUTHENTICATED"},{status:401});
        return Response.json(refreshes && boundary==="account changes"?other:identity);
      }
      if(path.endsWith("/csrf")){
        if(refreshes && boundary==="account changes"){started.resolve();await release.promise;}
        return Response.json({headerName:"X-XSRF-TOKEN",cookieName:"X"});
      }
      if(path.endsWith("/refresh")){
        refreshes++;
        if(boundary==="lost response")throw new TypeError("response lost");
        return new Response(null,{status:204});
      }
      return ++reads===1?Response.json({code:"EXPIRED"},{status:401}):Response.json({items:[]});
    }});
    const owner=new WebSession(client);await owner.restore();
    const generation=owner.snapshot().generation;
    const read=owner.get("/api/v1/bookings");
    if(boundary==="failed write"){
      assert.deepEqual(await read,{items:[]});assert.equal(marker,"invalid-marker");
      assert.equal(owner.snapshot().generation,generation);assert.equal(reads,2);
    }else{
      const rejected=assert.rejects(read);
      if(boundary==="account changes"){
        await started.promise;assert.notEqual(marker,old);
        owner.external("changed");release.resolve();
      }
      await rejected;
      if(boundary==="account changes"){await owner.restore();assert.equal(owner.snapshot().identity?.accountId,other.accountId);}
      else assert.equal(owner.snapshot().status,boundary==="lost response"?"unavailable":"expired");
      assert.equal(reads,1);
    }
    assert.equal(writes,boundary==="lost response"?0:1);
    if(boundary==="lost response")assert.equal(marker,old);
    else if(boundary!=="failed write")assert.match(marker,/^[a-f0-9-]{36}$/);
    assert.equal(refreshes,1);
  });
}

for (const timing of ["before failure", "during failure", "after failure"] as const) {
  test("online "+timing+" of refresh resumes owned reading once", async () => {
    const started = deferred<void>(), fail = deferred<void>();
    let checks = 0, rotations = 0, reads = 0, followup: Promise<void> | undefined;
    const owner = new WebSession({ ...transport(),
      restore: async () => { checks++; return identity; },
      refresh: async () => {
        rotations++; started.resolve(); await fail.promise;
        throw new ApiError(0, "NETWORK_UNAVAILABLE");
      },
      get: async () => { if (++reads === 1) throw new ApiError(401, "EXPIRED"); return {items:[]}; },
    });
    await owner.restore();
    const generation = owner.snapshot().generation;
    const off = owner.subscribe(() => {
      if (timing === "during failure" && owner.snapshot().status === "unavailable") followup = owner.retryUnavailable();
    });
    try {
      const reading = assert.rejects(owner.get("/api/v1/bookings"));
      await started.promise;
      if (timing === "before failure") {
        followup = owner.retryUnavailable();
        void owner.retryUnavailable();
        void owner.restore();
      }
      fail.resolve();
      await reading;
      if (timing === "after failure") followup = owner.retryUnavailable();
      await followup;
      assert.equal(owner.snapshot().status, "authenticated");
      assert.equal(owner.snapshot().generation, generation);
      assert.equal(checks, 2); assert.equal(rotations, 1);
      assert.deepEqual(await owner.get("/api/v1/bookings"), {items:[]});
    } finally { off(); }
  });
}

for (const outcome of ["success","revoked","offline","logout","switch","retry after"] as const) {
  test("queued online recovery is bounded on "+outcome, async t => {
    t.mock.timers.enable({ apis:["Date"], now:10000 });
    const started=deferred<void>(), settle=deferred<void>();
    const other={ ...identity, accountId:"22222222-2222-4222-8222-222222222222" };
    let checks=0, rotations=0;
    const owner=new WebSession({ ...transport(),
      login:async()=>other,
      restore:async()=>{
        if (++checks > 1 && outcome==="offline") throw new ApiError(0,"NETWORK_UNAVAILABLE");
        return identity;
      },
      refresh:async()=>{
        rotations++; started.resolve(); await settle.promise;
        if(outcome==="success")return identity;
        if(outcome==="revoked")throw new ApiError(401,"REVOKED");
        const error=new ApiError(0,"NETWORK_UNAVAILABLE");
        if(outcome==="retry after")error.retryAfterMs=2000;
        throw error;
      },
    });
    await owner.restore();
    const epoch=owner.snapshot().generation;
    const refreshing=owner.refresh();
    await started.promise;
    void owner.retryUnavailable(); void owner.retryUnavailable(); void owner.restore();
    if(outcome==="logout")await owner.logout();
    if(outcome==="switch")await owner.login("other","fixture");
    settle.resolve(); await refreshing;
    assert.equal(rotations,1);
    assert.equal(checks,outcome==="offline"?2:1);
    if(outcome==="success")assert.equal(owner.snapshot().generation,epoch);
    if(outcome==="revoked")assert.equal(owner.snapshot().status,"expired");
    if(outcome==="offline")assert.equal(owner.snapshot().status,"unavailable");
    if(outcome==="logout")assert.equal(owner.snapshot().identity,null);
    if(outcome==="switch")assert.equal(owner.snapshot().identity,other);
    if(outcome==="retry after"){
      await owner.retryUnavailable(); assert.equal(checks,1);
      t.mock.timers.tick(2000); await owner.retryUnavailable(); assert.equal(checks,2);
    }
  });
}
