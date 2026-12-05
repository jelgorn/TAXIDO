import { ApiError } from "./client.ts";
import { uuid } from "./bookings.ts";

export type CustomerFrame = { event: string; cursor: string | null; data: string };
const cursorPattern = /^[A-Za-z0-9_-]{66}$/;

async function conflictCode(response: Response): Promise<string> {
  const reader = response.body?.getReader();
  if (!reader) return "REALTIME_UNAVAILABLE";
  try {
    const bytes = new Uint8Array(1024);
    let length = 0;
    for (;;) {
      const {done, value} = await reader.read();
      if (done) break;
      if (length + value.length > bytes.length) return "REALTIME_UNAVAILABLE";
      bytes.set(value, length);
      length += value.length;
    }
    const code = JSON.parse(new TextDecoder().decode(bytes.subarray(0, length)))?.code;
    if (code === "RESYNC_REQUIRED" || code === "RIDE_TRACKING_INACTIVE") return code;
  } catch { /* An incomplete error body cannot establish an admission decision. */ }
  finally { await reader.cancel().catch(() => {}); }
  return "REALTIME_UNAVAILABLE";
}

// One HTTP attempt. The caller owns the applied cursor and decides when to reconnect.
// Awaiting each consumer prevents proof reads from racing the next durable event.
export async function* customerFrames(appliedCursor: string, signal: AbortSignal, trackingBooking?: string,
  request: typeof fetch = fetch, opened?: () => void): AsyncGenerator<CustomerFrame> {
  if (!cursorPattern.test(appliedCursor) || (trackingBooking !== undefined && !uuid(trackingBooking)))
    throw new ApiError(400, "INVALID_REQUEST");
  const path = "/api/v1/realtime/customer/stream" + (trackingBooking ? "?trackingBooking=" + trackingBooking : "");
  // The ingress waits 45 s against Spring's 15 s heartbeat. Apply the same idle bound
  // to the handshake and each pending read, without imposing a total stream lifetime.
  const idle = new AbortController();
  const streamSignal = AbortSignal.any([signal, idle.signal]);
  const timeout = () => setTimeout(() => idle.abort(), 45000);
  const handshake = timeout();
  let response: Response;
  let code = "REALTIME_UNAVAILABLE";
  try {
    response = await request(path, { method: "GET", signal:streamSignal, cache: "no-store", credentials: "same-origin",
      mode: "same-origin", redirect: "error", headers: { Accept: "text/event-stream", "Last-Event-ID": appliedCursor } });
    if (response.status === 409) code = await conflictCode(response);
  } finally { clearTimeout(handshake); }
  if (response.status !== 200 || response.headers.get("Content-Type")?.split(";")[0].trim().toLowerCase() !== "text/event-stream" || !response.body) {
    if (response.status !== 409) await response.body?.cancel();
    const error = new ApiError(response.status === 200 ? 502 : response.status, code);
    const retry = response.headers.get("Retry-After");
    if (retry !== null) {
      const ms = /^\d+$/.test(retry) ? Number(retry) * 1000 : Date.parse(retry) - Date.now();
      if (Number.isFinite(ms)) error.retryAfterMs = Math.max(0, ms);
    }
    throw error;
  }

  if (trackingBooking && response.headers.get("X-Tracking-Authorization") !== "lease-v1") {
    await response.body.cancel();
    throw new ApiError(409, "TRACKING_CAPABILITY_REQUIRED");
  }

  const reader = response.body.getReader();
  const decoder = new TextDecoder("utf-8", { fatal: true });
  const line = new Uint8Array(16384);
  let length = 0, bytes = 0;
  let event = "", cursor: string | null = null, data: string | null = null;
  try {
    opened?.();
    for (;;) {
      const deadline = timeout();
      let chunk: ReadableStreamReadResult<Uint8Array>;
      try { chunk = await reader.read(); } finally { clearTimeout(deadline); }
      if (chunk.done) throw new ApiError(0, "REALTIME_DISCONNECTED");
      for (const byte of chunk.value) {
        signal.throwIfAborted();
        if (++bytes > 32768) throw new ApiError(502, "INVALID_REALTIME_FRAME");
        if (byte !== 10) {
          if (length === line.length) throw new ApiError(502, "INVALID_REALTIME_FRAME");
          line[length++] = byte;
          continue;
        }
        const field = decoder.decode(line.subarray(0, line[length - 1] === 13 ? length - 1 : length));
        length = 0;
        if (!field) {
          if (data !== null) {
            if (!event || ((event === "location.latest" || event === "resync-required") !== (cursor === null)))
              throw new ApiError(502, "INVALID_REALTIME_FRAME");
            yield { event, cursor, data };
          } else if (cursor !== null || event) throw new ApiError(502, "INVALID_REALTIME_FRAME");
          event = "";
          cursor = data = null;
          bytes = 0;
          continue;
        }
        const separator = field.indexOf(":");
        const name = separator < 0 ? field : field.slice(0, separator);
        const value = separator < 0 ? "" : field.slice(separator + 1).replace(/^ /, "");
        if (name === "id") {
          if (cursor !== null || !cursorPattern.test(value)) throw new ApiError(502, "INVALID_REALTIME_FRAME");
          cursor = value;
        } else if (name === "event") {
          if (event) throw new ApiError(502, "INVALID_REALTIME_FRAME");
          event = value;
        } else if (name === "data") {
          if (data !== null) throw new ApiError(502, "INVALID_REALTIME_FRAME");
          data = value;
        }
      }
    }
  } finally {
    try { await reader.cancel(); } finally { reader.releaseLock(); }
  }
}
