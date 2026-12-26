import { customerRealtime, type CustomerRealtime } from "./customer-realtime.ts";
import { driverLocationApi, locationFrom, type DriverLocation } from "../../lib/api/driver-location.ts";
import { assignmentApi, assignmentFrom, assigned, type Assignment } from "../../lib/api/assignment.ts";
import { ApiError } from "../../lib/api/client.ts";
import { session, type WebSession } from "../../lib/api/session.ts";
import { bookingApi, uuid, type Booking, type BookingStatus } from "../../lib/api/bookings.ts";
export const statusLabels: Record<BookingStatus,string> = {
  SEARCHING: "Objednávka prijatá; vodič zatiaľ nepriradený", ASSIGNED: "Vodič bol priradený", ARRIVED: "Vodič dorazil",
  IN_PROGRESS: "Jazda prebieha", COMPLETED: "Jazda dokončená", CANCELLED: "Objednávka zrušená",
  EXPIRED: "Nenašli sme vodiča", ABORTED: "Jazda bola ukončená prevádzkovým zásahom", WAITING_PAYMENT: "Čaká sa na overenie platby",
};
export const cancellable = (status: BookingStatus) => status === "SEARCHING" || status === "ASSIGNED" || status === "ARRIVED";
export type CommandState = "idle"|"sending"|"sent"|"failed";
export const terminal = (status: BookingStatus) => ["COMPLETED","CANCELLED","EXPIRED","ABORTED","WAITING_PAYMENT"].includes(status);
export type RatingState = "idle"|"sending"|"error"|"uncertain"|"saved";
export const emptyDetail = { ratingState:"idle" as RatingState, commandState:"idle" as CommandState, tracking: false, location: null as DriverLocation | null, locationMessage: "Aktuálna poloha vodiča nie je dostupná.", assignment: null as Assignment | null, booking: null as Booking | null, loadedAt: null as number | null, stale: true, verified: false, busy: false, confirming: false, cancelUncertain: false, message: "Overujeme prihlásenie…" };
/** One mounted detail owns one flight; even aborted transports must settle before another starts. */
export class BookingDetail {
  private state = emptyDetail;
  private listeners = new Set<() => void>();
  private timer: ReturnType<typeof setTimeout> | undefined;
  private controller: AbortController | null = null;
  private mounted = false; private visible = false; private flight = false; private epoch = 0;
  private needsDetail = false;
  private failures = 0; private notBefore = 0; private ownerKey = "";
  private accountId: string | null = null;
  private locationApi: typeof driverLocationApi; private locationController: AbortController | null = null; private locationRevision=0; private lastLocationRead=-Infinity; private locationBinding=""; private expiryTimer: ReturnType<typeof setTimeout> | undefined;
  private gpsNotBefore=0; private gpsFailures=0;
  private assignments: typeof assignmentApi; private id: string; private owner: WebSession; private api: typeof bookingApi; private now: () => number;
  private realtime: CustomerRealtime | null;
  get canTrack() { return !this.realtime || this.realtime.trackingEnabled; }
  location() { return this.realtime?.trackingEnabled ? this.realtime.location(this) : this.state.location; }
  constructor(id: string, owner = session, api = bookingApi, now = Date.now, assignments = assignmentApi, locations = driverLocationApi, realtime = customerRealtime) { this.realtime = realtime; this.locationApi=locations; this.assignments=assignments; this.id=id; this.owner=owner; this.api=api; this.now=now; }
  snapshot = () => this.state;
  subscribe = (listener: () => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };
  private publish(patch: Partial<typeof emptyDetail>) { this.state = { ...this.state, ...patch }; this.listeners.forEach(l=>l()); }
  private stop() { this.realtime?.track?.(this, null); this.clearLocation(); clearTimeout(this.timer); this.timer = undefined; this.controller?.abort(); this.epoch++; }
  private clearLocation(message="Aktuálna poloha vodiča nie je dostupná.") {
    clearTimeout(this.expiryTimer);this.expiryTimer=undefined;this.locationController?.abort();this.locationController=null;this.locationRevision++;
    this.publish({location:null,locationMessage:message});
  }
  setTracking(enabled:boolean) {
    if(!enabled){this.realtime?.track?.(this, null);this.clearLocation();this.gpsFailures=0;this.publish({tracking:false});return;}
    if(!this.canTrack || !this.eligible() || !this.state.assignment || this.state.stale)return;
    if(this.state.tracking)return;
    this.gpsFailures=0;
    this.publish({tracking:true});
    if (this.realtime?.trackingEnabled)
      this.realtime.track(this, this.id, this.state.assignment.driverId + ":" + this.state.assignment.vehicle.vehicleId);
    else void this.refresh();
  }
  private expireLocation = () => {
    clearTimeout(this.expiryTimer);this.expiryTimer=undefined;
    const p=this.state.location;if(!p)return;
    const remaining=Date.parse(p.expiresAt)-this.now();
    if(remaining<=0)this.clearLocation("Posledná poloha už nie je aktuálna.");
    else this.expiryTimer=setTimeout(this.expireLocation,remaining);
  };
  private eligible() { const s = this.owner.snapshot(); return this.mounted && this.visible && s.status === "authenticated" && !!s.identity?.roles.includes("CUSTOMER") && uuid(this.id); }
  connect() {
    this.mounted = true;
    const sync = () => {
      const s = this.owner.snapshot(), key = s.generation+":"+s.status+":"+s.identity?.accountId;
      if (key === this.ownerKey) return;
      this.ownerKey = key; this.stop();this.locationBinding="";
      if (s.status === "authenticated" && s.identity && s.identity.accountId !== this.accountId) {
        this.accountId = s.identity.accountId; this.failures = 0; this.notBefore = 0;this.gpsFailures=0;this.gpsNotBefore=0;
      }
      this.state = emptyDetail; this.publish({ message: "Na zobrazenie jazdy sa prihláste." });
      if (this.eligible()) void this.refresh();
    };
    const off = this.owner.subscribe(sync); sync();
    const offLocation = this.realtime?.trackingEnabled ? this.realtime.subscribeLocation(() => {
      if (!this.eligible() || !this.state.tracking) return;
      this.publish({locationMessage: this.location() ? "Posledná overená poloha vodiča" : "Aktuálna poloha vodiča nie je dostupná."});
    }) : undefined;
    let revision = this.realtime?.snapshot().revision;
    const offRealtime = this.realtime?.subscribe(() => {
      if (!this.eligible()) return;
      const event = this.realtime?.snapshot();
      if (!event?.healthy) {
        this.notBefore = Math.max(this.notBefore, this.realtime?.retryAt ?? 0);
        this.schedule();
        return;
      }
      if (revision === event.revision) return;
      revision = event.revision;
      clearTimeout(this.timer);
      this.needsDetail = true;
      this.publish({ stale:true, confirming:false });
      if (!this.flight) void this.refresh();
    });
    return () => { this.mounted = false; this.needsDetail = false; this.stop(); offLocation?.(); offRealtime?.(); off(); this.ownerKey=""; this.state = emptyDetail; };
  }
  foreground(visible: boolean) {
    if (visible === this.visible) return;
    this.visible = visible; this.stop(); this.publish({ assignment: null, stale: true, verified: false, confirming: false });
    if (!visible && this.realtime?.trackingEnabled) this.publish({tracking:false});
    if (visible && (!this.state.booking || !terminal(this.state.booking.status))) void this.refresh();
  }
  focus() {
    if (this.state.booking && terminal(this.state.booking.status)) return;
    if (!this.realtime?.snapshot().healthy && (this.state.loadedAt === null || this.now() - this.state.loadedAt >= 10_000)) void this.refresh();
  }
  private schedule() {
    clearTimeout(this.timer); this.timer = undefined;
    if (this.realtime?.snapshot().healthy && !this.needsDetail || !this.eligible() || this.flight || this.failures >= 5 || this.state.booking && terminal(this.state.booking.status)) return;
    const delay = Math.max(10_000, Math.max(this.notBefore, this.realtime?.retryAt ?? 0) - this.now());
    if (delay > 2_147_483_647) return;
    this.timer = setTimeout(()=>{ this.timer = undefined; void this.refresh(); },delay);
  }
  private acceptSnapshot(booking: Booking) {
    const previous = this.state.booking;
    if (previous && terminal(previous.status) && previous.status !== "WAITING_PAYMENT" && previous.status !== booking.status) return false;
    const sameAssignment = previous && assigned(previous.status) && assigned(booking.status)
      && previous.driver?.driverId === booking.driver?.driverId && previous.vehicle?.vehicleId === booking.vehicle?.vehicleId;
    if (!sameAssignment && this.locationBinding) {
      this.realtime?.track?.(this, null);
      this.clearLocation();
      this.locationBinding = "";
    }
    if (!assigned(booking.status)) this.realtime?.track?.(this, null);
    this.publish({
      booking, verified: true, loadedAt: this.now(), stale: this.state.stale && !!this.state.assignment && !!sameAssignment,
      ...(!sameAssignment ? { assignment: null } : {}),
      ...(!assigned(booking.status) ? { tracking: false } : {}),
      ...(!cancellable(booking.status) || previous && previous.status !== booking.status ? { confirming: false } : {}),
    });
    return true;
  }
  async refresh() {
    if (!this.eligible() || this.flight) return;
    if (this.now() < Math.max(this.notBefore, this.realtime?.retryAt ?? 0)) { this.schedule(); return; }
    this.needsDetail = false;
    clearTimeout(this.timer); this.timer = undefined;
    const s = this.owner.snapshot(), epoch = this.epoch, controller = new AbortController(); this.controller = controller; this.flight = true;
    const current = () => this.eligible() && this.epoch === epoch && this.owner.snapshot().generation === s.generation && this.owner.snapshot().identity?.accountId === s.identity!.accountId;
    this.publish({ busy: true });
    try {
      const read = () => this.api.detail(this.owner,this.id,s.identity!.accountId,current,controller.signal);
      const booking = await (this.realtime ? this.realtime.read(read) : read());
      if (!current() || this.needsDetail) return;
      this.realtime?.observeRest();
      if (!this.acceptSnapshot(booking)) return;
      let assignment: Assignment | null = null;
      if(assigned(booking.status)) {
        try {
          const read = () => this.assignments.get(this.owner,booking,s.identity!.accountId,current,controller.signal);
          assignment = assignmentFrom(await (this.realtime ? this.realtime.read(read) : read()),booking);
        }
        catch(error) {
          if(error instanceof ApiError && (error.code==="SESSION_CHANGED" || [401,403].includes(error.status))) throw error;
          const failure=new ApiError(503,"ASSIGNMENT_UNAVAILABLE");
          if(error instanceof ApiError)failure.retryAfterMs=error.retryAfterMs;
          throw failure;
        }
        if(!current())return;
        if(booking.driver && (booking.driver.driverId!==assignment.driverId || booking.vehicle?.vehicleId!==assignment.vehicle.vehicleId))throw new ApiError(502,"INVALID_ASSIGNMENT");
      }
      if(!assignment){this.clearLocation();this.publish({tracking:false});this.locationBinding="";}
      else {
        const binding=assignment.driverId+":"+assignment.vehicle.vehicleId;
        if(this.locationBinding!==binding){this.clearLocation();this.locationBinding=binding;}
        if (this.state.tracking && this.realtime?.trackingEnabled) this.realtime.track(this, this.id, binding);
        this.expireLocation();
        if(!this.realtime && this.state.tracking && this.gpsFailures<5 && this.now()>=this.gpsNotBefore && this.now()-this.lastLocationRead>=20_000) {
          this.lastLocationRead=this.now();const revision=this.locationRevision, gps=new AbortController();this.locationController=gps;
          const gpsCurrent=()=>current() && this.state.tracking && this.locationRevision===revision;
          try {
            const result=await this.locationApi.get(this.owner,this.id,s.identity!.accountId,gpsCurrent,AbortSignal.any([controller.signal,gps.signal]));
            if(!current())return;
            if(gpsCurrent()){
              const point=result===null?null:locationFrom(result,this.now());
              this.gpsFailures=0;this.gpsNotBefore=0;
              this.clearLocation();
              if(point!==null){this.publish({location:point,locationMessage:"Posledná overená poloha vodiča"});this.expireLocation();}
            }
          } catch(error) {
            if(!current())return;
            if(gpsCurrent()){
              this.clearLocation("Polohu sa nepodarilo overiť. Neznamená to, že sa vodič odpojil.");
              if(error instanceof ApiError && (error.code==="SESSION_CHANGED" || [401,403].includes(error.status)))throw error;
              this.gpsFailures++;
              this.gpsNotBefore=this.now()+Math.max(Math.min(120_000,20_000*2**Math.min(3,this.gpsFailures-1)),error instanceof ApiError?error.retryAfterMs??0:0);
              if(this.gpsFailures>=5)this.publish({locationMessage:"Polohu sa nepodarilo overiť. Pre nový pokus vypnite a znovu zapnite sledovanie."});
            }
          }
        }
      }
      this.failures = 0; this.notBefore = 0;
      if (this.needsDetail) return;
      this.publish({ assignment, booking, loadedAt: this.now(), stale: false, cancelUncertain: false, ...(this.state.ratingState === "uncertain" ? {ratingState: booking.rating ? "saved" as const : "error" as const} : {}), message: booking.status === "WAITING_PAYMENT" ? "Platba zatiaľ nie je overená. Kontaktujte podporu, ak stav pretrváva." : "" });
    } catch (error) {
      if (!current()) return;
      if (this.realtime?.snapshot().healthy) this.needsDetail = true;
      this.clearLocation();
      if (error instanceof ApiError && error.code === "SESSION_CHANGED") { this.owner.external("changed"); return; }
      const denied = error instanceof ApiError && [401,403,404].includes(error.status);
      this.failures = denied ? 5 : this.failures + 1;
      this.notBefore = this.now() + Math.max(Math.min(120_000,10_000 * 2 ** (this.failures - 1)),error instanceof ApiError ? error.retryAfterMs ?? 0 : 0);
      this.publish({ ...(denied ? { booking: null, loadedAt: null, assignment: null, tracking: false, confirming: false } : {}), stale: true, ...(error instanceof ApiError && error.code === "ASSIGNMENT_UNAVAILABLE" ? {} : { verified: false }), message: denied ? "Táto jazda nie je dostupná." : "Stav jazdy sa nepodarilo načítať. Skúste ho obnoviť." });
    } finally { this.flight = false; if (current()) this.publish({ busy: false }); if (this.eligible()) { if (this.epoch !== epoch || this.needsDetail && this.failures < 5) void this.refresh(); else this.schedule(); } }
  }
  async rate(stars: number) {
    if (!this.eligible() || this.flight || this.state.stale || this.state.booking?.status !== "COMPLETED" || this.state.booking.rating || !this.state.booking.driver) return;
    this.stop(); const s=this.owner.snapshot(), epoch=this.epoch, controller=new AbortController();this.controller=controller;this.flight=true;
    const current=()=>this.eligible() && this.epoch===epoch && this.owner.snapshot().generation===s.generation && this.owner.snapshot().identity?.accountId===s.identity!.accountId;
    this.publish({busy:true,ratingState:"sending"});
    try { await this.api.rate(this.id,stars,s.identity!.accountId,current,controller.signal); }
    catch { /* Reconcile even a lost response before allowing an explicit new attempt. */ }
    finally {
      this.flight=false;
      if(current()){
        await this.refresh();
        if(current())this.publish({ratingState:this.state.booking?.rating?"saved":this.state.stale?"uncertain":"error"});
      }else if(this.eligible())void this.refresh();
    }
  }
  /** A failed driver/vehicle read must not trap the customer: the booking itself was just verified and the server decides. */
  get actionable() { return !this.state.stale || this.state.verified; }
  confirmCancel() { if (this.eligible() && !this.flight && this.actionable && this.state.booking && cancellable(this.state.booking.status)) this.publish({ confirming: true }); }
  dismissCancel() { this.publish({ confirming: false }); }
  async cancel() {
    if (!this.eligible() || this.flight || !this.state.confirming || !this.actionable || !this.state.booking || !cancellable(this.state.booking.status)) return;
    this.stop(); const epoch = this.epoch, s = this.owner.snapshot(), controller = new AbortController(); this.controller = controller; this.flight = true;
    const current = () => this.eligible() && this.epoch === epoch && this.owner.snapshot().generation === s.generation && this.owner.snapshot().identity?.accountId === s.identity!.accountId;
    this.publish({ assignment: null, busy: true, stale: true, confirming: false, cancelUncertain: true, message: "Rušíme objednávku…" });
    try { await this.api.cancel(this.id,s.identity!.accountId,current,controller.signal); } catch { /* Lost receipts require GET, never mutation replay. */ }
    finally { this.flight = false; if (current()) { this.publish({ busy: false }); await this.refresh(); } else if (this.eligible()) void this.refresh(); }
  }
  async command(action: Parameters<typeof bookingApi.command>[1], body: Parameters<typeof bookingApi.command>[2] = {}) {
    if (!this.eligible() || this.flight || !this.actionable || !this.state.booking || terminal(this.state.booking.status)) return;
    this.stop(); const epoch = this.epoch, s = this.owner.snapshot(), controller = new AbortController(); this.controller = controller; this.flight = true;
    const current = () => this.eligible() && this.epoch === epoch && this.owner.snapshot().generation === s.generation && this.owner.snapshot().identity?.accountId === s.identity!.accountId;
    this.publish({ busy: true, stale: true, confirming: false, commandState: "sending" });
    let sent = false;
    try { await this.api.command(this.id,action,body,s.identity!.accountId,current,controller.signal); sent = true; } catch { /* The following GET shows what really happened. */ }
    finally { this.flight = false; if (current()) { this.publish({ busy: false, commandState: sent ? "sent" : "failed" }); await this.refresh(); } else if (this.eligible()) void this.refresh(); }
  }
}
