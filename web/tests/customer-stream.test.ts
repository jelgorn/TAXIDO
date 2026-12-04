import { test } from "node:test";
import assert from "node:assert/strict";
import { createServer } from "node:http";
import { once } from "node:events";
import { customerFrames } from "../src/lib/api/customer-stream.ts";

const applied = "A".repeat(66), received = "B".repeat(66);

test("HTTP streams fragmented frames, releases the socket, and reconnects only from the caller's checkpoint", {timeout: 10000}, async () => {
  const cursors: string[] = [];
  const closed = Promise.withResolvers<void>();
  const server = createServer((req, res) => {
    assert.equal(req.url, "/api/v1/realtime/customer/stream");
    assert.equal(req.headers.accept, "text/event-stream");
    cursors.push(String(req.headers["last-event-id"]));
    res.on("close", () => closed.resolve());
    res.writeHead(200, {"Content-Type":"text/event-stream;charset=utf-8"});
    res.write(": heartbeat\r\n\r\nevent:\n\neve");
    setImmediate(() => res.write("nt: booking.changed\nid: " + received + "\ndata: {}\n\nevent: location.latest\ndata: {}\n\n"));
  });
  server.listen(0, "127.0.0.1");
  try {
    await once(server, "listening");
    const address = server.address();
    assert.ok(address && typeof address === "object");
    const request: typeof fetch = (path, init) => {
      assert.equal(init?.credentials, "same-origin");
      assert.equal(init?.redirect, "error");
      assert.equal(init?.cache, "no-store");
      return fetch(new URL(String(path), "http://127.0.0.1:" + address.port), init);
    };
    for (let attempt = 0; attempt < 2; attempt++) {
      const frames = customerFrames(applied, new AbortController().signal, undefined, request);
      try {
        assert.deepEqual((await frames.next()).value, {event:"booking.changed", cursor:received, data:"{}"});
        assert.deepEqual((await frames.next()).value, {event:"location.latest", cursor:null, data:"{}"});
      } finally { await frames.return(undefined); }
      await closed.promise;
    }
    assert.deepEqual(cursors, [applied, applied]);
  } finally { server.closeAllConnections(); server.close(); }
});

test("incomplete, oversized or ambiguous frames never publish", async () => {
  for (const body of ["event: booking.changed\nid: " + received + "\ndata: {}\n",
    "event: location.latest\nid: " + received + "\ndata: {}\n\n", ":".repeat(16385),
    "event: booking.changed\ndata: {}\n\n", "id: " + received + "\n\n"]) {
    const frames = customerFrames(applied, new AbortController().signal, undefined, async () =>
      new Response(body, {headers: {"Content-Type":"text/event-stream"}}));
    await assert.rejects(frames.next(), /INVALID_REALTIME_FRAME|REALTIME_DISCONNECTED/);
  }
});

test("Retry-After reaches the owner without an implicit retry", async () => {
  for (const seconds of [0, 120]) {
    let calls = 0;
    const frames = customerFrames(applied, new AbortController().signal, undefined, async () => {
      calls++;
      return new Response(null, {status:503, headers:{"Retry-After":String(seconds)}});
    });
    await assert.rejects(frames.next(), {status:503, retryAfterMs:seconds * 1000});
    assert.equal(calls, 1);
  }
});
