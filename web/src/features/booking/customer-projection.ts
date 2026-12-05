import { ApiError, readContractJson } from "../../lib/api/client.ts";
import { bookingFrom, instant, uuid } from "../../lib/api/bookings.ts";
import { assigned, assignmentFrom } from "../../lib/api/assignment.ts";
import { paymentFrom } from "../../lib/api/payments.ts";
import { intentFrom } from "../../lib/api/payment-intents.ts";
import type { CustomerFrame } from "../../lib/api/customer-stream.ts";

const resync = () => new ApiError(409, "RESYNC_REQUIRED");
function object(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw resync();
  return value as Record<string, unknown>;
}
function collection(value: unknown): unknown[] {
  // Maximum configurable RT-02A snapshotLimit, independent of the history page count.
  if (!Array.isArray(value) || value.length > 500) throw resync();
  return value;
}
const isCursor = (value: unknown): value is string => typeof value === "string" && /^[A-Za-z0-9_-]{66}$/.test(value);
function activeFrom(raw: unknown, customerId: string) {
  const active = object(raw);
  const seen = new Set<string>();
  const bookings = (values: unknown, operational: boolean) => collection(values).map(row => {
    const item = object(row), booking = bookingFrom(item.booking);
    const isActive = booking.status === "SEARCHING" || assigned(booking.status);
    if (booking.customerId !== customerId || seen.has(booking.bookingId) || isActive !== operational) throw resync();
    seen.add(booking.bookingId);
    if (!assigned(booking.status) && item.assignment !== null) throw resync();
    const assignment = assigned(booking.status) ? assignmentFrom(item.assignment, booking) : null;
    const payment = paymentFrom(item.payment, {...booking, ...booking.price});
    return {booking, assignment, payment};
  });
  const current = bookings(active.bookings, true), recovery = bookings(active.paymentRecovery, false);
  const byId = new Map([...current, ...recovery].map(row => [row.booking.bookingId, row.booking]));
  const intents = new Set<string>();
  const paymentIntents = collection(active.paymentIntents).map(value => {
    const item = object(value);
    if (!uuid(item.intentId) || !uuid(item.quoteId) || intents.has(item.intentId) || typeof item.checkoutResolved !== "boolean" ||
        item.checkoutResolved && item.status !== "EXPIRED" && item.status !== "REJECTED") throw resync();
    intents.add(item.intentId);
    const intent = intentFrom(item, item.intentId, item.quoteId, true);
    if (intent.bookingId !== null) {
      const bound = byId.get(intent.bookingId);
      if (!bound || bound.quoteId !== intent.quoteId || bound.paymentMethod !== intent.method ||
          bound.price.grossTotal !== intent.amount || bound.price.currency !== intent.currency) throw resync();
    }
    return {...intent, checkoutResolved: item.checkoutResolved};
  });
  return {bookings: current, paymentRecovery: recovery, paymentIntents};
}

const aggregates = new Map([["booking.changed","BOOKING"], ["payment.changed","PAYMENT"], ["payment-intent.changed","PAYMENT_INTENT"]]);
type Checkpoint = {active: ReturnType<typeof activeFrom>; cursor: string; historyGeneration: number};
type ReadProof = (eventId: string, cursor: string) => Promise<unknown>;

/** One instance per verified customer/session. Never persist financial data, GPS or cursors. */
export class CustomerProjection {
  private customerId: string;
  private generation = 0;
  private checkpoint: Checkpoint | null = null;
  private revisions = new Map<string, number>();
  private seen = new Map<string, string>();

  constructor(customerId: string) {
    if (!uuid(customerId)) throw resync();
    this.customerId = customerId;
  }
  snapshot = () => this.checkpoint;

  // New evidence fences pending reads even when the REST values are identical.
  observeRest() { this.generation++; }

  async bootstrap(read: () => Promise<unknown>) {
    const before = this.checkpoint;
    const ticket = ++this.generation;
    const response = object(await read());
    if (this.checkpoint !== before || this.generation !== ticket || response.historyAction !== "INVALIDATE_ALL" || !isCursor(response.watermark)) throw resync();
    const active = activeFrom(response.value, this.customerId);
    this.revisions.clear();
    this.seen.clear();
    this.checkpoint = {active, cursor: response.watermark, historyGeneration: (this.checkpoint?.historyGeneration ?? 0) + 1};
  }

  async apply(frame: CustomerFrame, proof: ReadProof, now = Date.now) {
    const before = this.checkpoint;
    const ticket = this.generation;
    const expected = aggregates.get(frame.event);
    if (!before || !expected || !isCursor(frame.cursor)) throw resync();
    const data = object(await readContractJson(new Response(frame.data)));
    const payload = object(data.payload);
    const revision = data.aggregateRevision;
    if ("recipient" in data || "recipientScope" in data || data.schemaVersion !== 1 || data.eventType !== frame.event || data.aggregateType !== expected ||
        !uuid(data.eventId) || !uuid(data.aggregateId) || payload.snapshotId !== data.aggregateId ||
        Object.keys(payload).length !== 1 || data.cursor !== frame.cursor ||
        typeof revision !== "number" || !Number.isSafeInteger(revision) || revision < 1 ||
        !instant(data.occurredAt) || !instant(data.expiresAt) || Date.parse(data.expiresAt) <= Date.parse(data.occurredAt) ||
        Date.parse(data.expiresAt) <= now() || this.generation !== ticket || this.checkpoint !== before) throw resync();
    const key = expected + "/" + data.aggregateId;
    const identity = key + "/" + revision;
    const duplicate = this.seen.get(data.eventId);
    if (duplicate !== undefined) {
      if (identity !== duplicate) throw resync();
      return;
    }
    const previous = this.revisions.get(key);
    if (previous !== undefined && revision > previous + 1 || this.seen.size >= 512) throw resync();
    let next = before;
    let covered = previous;
    if (previous === undefined || revision > previous) {
      const response = object(await proof(data.eventId, frame.cursor));
      const change = object(response.value);
      if (change.aggregateType !== expected || change.aggregateId !== data.aggregateId ||
          typeof change.present !== "boolean" || change.historyAction !== "INVALIDATE_ALL" ||
          typeof response.aggregateRevision !== "number" || !Number.isSafeInteger(response.aggregateRevision) ||
          response.aggregateRevision < revision) throw resync();
      const active = activeFrom(change.active, this.customerId);
      if (!change.present && (expected === "PAYMENT_INTENT" ? active.paymentIntents.some(i => i.intentId === data.aggregateId) :
          [...active.bookings, ...active.paymentRecovery].some(row => row.booking.bookingId === data.aggregateId))) throw resync();
      covered = response.aggregateRevision;
      next = {...before, active, historyGeneration: before.historyGeneration + 1};
    }
    if (this.generation !== ticket || this.checkpoint !== before || Date.parse(data.expiresAt) <= now()) throw resync();
    this.revisions.set(key, covered!);
    this.seen.set(data.eventId, identity);
    this.checkpoint = {...next, cursor: frame.cursor};
  }
}
