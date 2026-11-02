import { ApiError } from "../../lib/api/client.ts";
import { session, type WebSession } from "../../lib/api/session.ts";
import { bookingApi, type BookingItem } from "../../lib/api/bookings.ts";
export type BookingScope = "ACTIVE" | "HISTORY";
export const emptyList = { scope: "ACTIVE" as BookingScope, items: [] as BookingItem[], nextCursor: null as string | null, loadedAt: null as number | null, busy: false, stale: true, message: "Overujeme zákaznícku session…" };
/** Mounted read-only list. Tabs invalidate rather than share cursors; no persistent cache or polling. */
export class CustomerBookingList {
  private state = emptyList;
  private listeners = new Set<() => void>();
  private mounted = false; private visible = true; private flight = false; private pending = false;
  private epoch = 0; private key = ""; private accountId: string | null = null;
  private controller: AbortController | null = null;
  private seen = new Set<string>(); private failures = 0; private notBefore = 0;
  private owner: WebSession; private api: Pick<typeof bookingApi,"list">; private now: () => number;
  constructor(owner = session, api: Pick<typeof bookingApi,"list"> = bookingApi, now = Date.now) { this.owner=owner;this.api=api;this.now=now; }
  snapshot = () => this.state;
  subscribe = (listener: () => void) => {this.listeners.add(listener);return ()=>{this.listeners.delete(listener);};};
  private publish(patch: Partial<typeof emptyList>) {this.state={...this.state,...patch};this.listeners.forEach(l=>l());}
  private eligible() {const s=this.owner.snapshot();return this.mounted && this.visible && s.status==="authenticated" && !!s.identity?.roles.includes("CUSTOMER");}
  private invalidate() {
    this.controller?.abort();this.epoch++;this.seen.clear();this.pending=true;
    this.state={...emptyList,scope:this.state.scope};this.publish({message:"Načítavame vlastné objednávky…"});
    void this.request(true);
  }
  connect() {
    this.mounted=true;
    const sync=()=>{
      const s=this.owner.snapshot(), key=s.generation+":"+s.status+":"+s.identity?.accountId;
      if(key===this.key)return;this.key=key;
      // A read-triggered session refresh must not start another immediate list/refresh loop.
      if(s.status==="refreshing" && this.flight){this.failures++;this.notBefore=Math.max(this.notBefore,this.now()+Math.min(120_000,10_000*2**Math.min(4,this.failures-1)));}
      if(s.status==="authenticated" && s.identity?.accountId!==this.accountId) {this.accountId=s.identity!.accountId;this.failures=0;this.notBefore=0;}
      this.invalidate();
      if(!this.eligible())this.publish({message:"Zoznam vyžaduje aktuálne CUSTOMER prihlásenie."});
    };
    const off=this.owner.subscribe(sync);sync();
    return ()=>{this.mounted=false;this.controller?.abort();this.epoch++;this.pending=false;this.key="";off();this.state=emptyList;};
  }
  select(scope: BookingScope) {if(scope!==this.state.scope){this.state={...this.state,scope};this.invalidate();}}
  foreground(visible: boolean) {
    if(visible===this.visible)return;this.visible=visible;
    if(!visible){this.controller?.abort();this.epoch++;this.pending=false;this.publish({busy:false,stale:true});}
    else this.invalidate();
  }
  focus() {if(this.state.loadedAt===null || this.now()-this.state.loadedAt>=30_000)this.refresh();}
  refresh() {if(!this.flight)void this.request(true);}
  more() {if(!this.flight && !this.state.stale && this.state.nextCursor)void this.request(false);}
  private async request(reset: boolean) {
    if(!this.eligible() || this.flight)return;
    if(this.now()<this.notBefore){this.pending=false;this.publish({message:"Pred ďalším načítaním počkajte do konca dočasného obmedzenia; potom obnovte zoznam manuálne."});return;}
    const cursor=reset?null:this.state.nextCursor;
    if(!reset && (!cursor || this.seen.has(cursor)))return;
    this.pending=false;this.flight=true;
    const s=this.owner.snapshot(), epoch=this.epoch, scope=this.state.scope, controller=new AbortController();this.controller=controller;
    const current=()=>this.eligible() && this.epoch===epoch && this.owner.snapshot().generation===s.generation && this.owner.snapshot().identity?.accountId===s.identity!.accountId;
    this.publish({busy:true,...(reset?{stale:true}:{}),message:"Načítavame vlastné objednávky…"});
    try {
      const page=await this.api.list(this.owner,scope,cursor,s.identity!.accountId,current,controller.signal,20);
      if(!current())return;
      if(page.nextCursor && (page.nextCursor===cursor || !reset && this.seen.has(page.nextCursor)))throw new ApiError(502,"INVALID_BOOKING_LIST");
      const items=new Map((reset?[]:this.state.items).map(i=>[i.bookingId,i]));
      for(const item of page.items)items.set(item.bookingId,item);
      if(reset)this.seen.clear();if(cursor)this.seen.add(cursor);
      this.failures=0;this.notBefore=0;
      this.publish({items:[...items.values()],nextCursor:page.nextCursor,loadedAt:this.now(),stale:false,message:"Zoznam overený serverom. Zmeny objednávok medzi stránkami overíte obnovením zoznamu."});
    } catch(error) {
      if(!current())return;
      if(error instanceof ApiError && error.code==="SESSION_CHANGED"){this.owner.external("changed");return;}
      this.failures++;this.notBefore=this.now()+Math.max(Math.min(120_000,10_000*2**Math.min(4,this.failures-1)),error instanceof ApiError?error.retryAfterMs??0:0);
      const denied=error instanceof ApiError && [401,403,404].includes(error.status);
      this.publish({...(denied?{items:[],nextCursor:null,loadedAt:null}:{}),stale:true,message:error instanceof ApiError && error.status===401?"Platnosť prihlásenia vypršala. Prihláste sa znova.":denied?"Objednávky nie sú dostupné pre túto session. Prihláste sa ako oprávnený CUSTOMER.":"Zoznam sa nepodarilo overiť. Posledné výsledky môžu byť zastarané. Obnovte ich manuálne po chvíli."});
    } finally {
      this.flight=false;if(current())this.publish({busy:false});
      if(this.pending && this.eligible())void this.request(true);
    }
  }
}
