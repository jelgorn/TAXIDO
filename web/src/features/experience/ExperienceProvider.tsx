"use client";
import { createContext, useCallback, useContext, useEffect, useReducer, useRef, useState, useSyncExternalStore } from "react";
import { emptyRoute, routeReducer, routeLabels, routeReady, type RouteAction } from "@/features/route/draft";
import { PendingRide, emptyCheckout } from "@/features/route/pending-ride";
import { BookingCreation, initialBooking } from "@/features/booking/create-booking";
import { RideEstimates, initialEstimate } from "@/features/route/ride-options";
import type { RideCategory } from "@/lib/api/ride-options";
import type { PriceQuote } from "@/lib/api/quotes";
import { usePathname, useRouter } from "next/navigation";
import { customerRealtime } from "@/features/booking/customer-realtime";
import { session, connectSession, initialSession } from "@/lib/api/session";
import { vehicles } from "@/components/design/RidePicker";
import {
  routes,
  pageForPath,
  authForPath,
  authPath,
  legalForPath,
  legalPath,
  type Page,
} from "@/lib/routes";
const hiddenRoute = emptyRoute();
function routeVisible(status: ReturnType<typeof session.snapshot>["status"]) {
  return status === "anonymous" || status === "authenticated" || status === "expired";
}
function useExperienceState() {
  const router = useRouter(),
    pathname = usePathname() ?? "/",
    page = pageForPath(pathname),
    auth = authForPath(pathname),
    legalTab = legalForPath(pathname),
    rideStep = pathname === routes.selection ? 2 : 1;
  const [car, setCar] = useState(0),
    [demoPickup, setDemoPickup] = useState("Hodžovo námestie"),
    [demoDest, setDemoDest] = useState("Eurovea"),
    [demoLogged, setLogged] = useState(false),
    [email, setEmail] = useState(""),
    [notice, setNotice] = useState(""),
    [trip, setTrip] = useState("confirmed"),
    [rideTab, setRideTab] = useState("História"),
    [receipt, setReceipt] = useState(false),
    [accountTab, setAccountTab] = useState("Osobné údaje"),
    [query, setQuery] = useState(""),
    [support, setSupport] = useState(false),
    [register, setRegister] = useState(false),
    [driverSent, setDriverSent] = useState(false),
    [cancel, setCancel] = useState(false),
    [authNext, setAuthNext] = useState<Page>("account"),
    [payment, setPayment] = useState("Platobná karta"),
    [pickupNote, setPickupNote] = useState("Hlavný vstup pri námestí");
  const backendEnabled = process.env.NEXT_PUBLIC_BACKEND_ENABLED === "true";
  const authSession = useSyncExternalStore(session.subscribe, session.snapshot, () => initialSession);
  const [draft, reduceRoute] = useReducer(routeReducer, undefined, emptyRoute);
  const routeDraft = backendEnabled && !routeVisible(authSession.status) ? hiddenRoute : draft;
  const [checkout] = useState(() => new PendingRide());
  const checkoutState = useSyncExternalStore(checkout.subscribe, checkout.snapshot, () => emptyCheckout);
  const [searchId, setSearchId] = useState<string | null>(null);
  const [bookingCreation] = useState(() => new BookingCreation());
  const bookingState = useSyncExternalStore(bookingCreation.subscribe, bookingCreation.snapshot, () => initialBooking);
  const paymentLocked = backendEnabled && !bookingState.booking && !["idle","profile"].includes(bookingState.status);
  useEffect(() => backendEnabled ? bookingCreation.connect() : undefined, [backendEnabled, bookingCreation]);
  const restoreCheckout = useCallback((quote: PriceQuote) => {
    const restored = checkout.restoreQuote(quote, routeDraft.revision);
    if (restored === "restored") reduceRoute({ type: "restore-quote", ...quote.route.request });
    return !!restored;
  }, [checkout, routeDraft.revision]);
  function dispatchRoute(action: RouteAction) {
    if (paymentLocked || (backendEnabled && !routeVisible(session.snapshot().status))) return;
    checkout.clear();
    reduceRoute(action);
  }
  useEffect(() => { if (!paymentLocked) checkout.navigate(pathname); }, [checkout, pathname, paymentLocked]);
  useEffect(() => {
    window.addEventListener("focus", checkout.expire);
    document.addEventListener("visibilitychange", checkout.expire);
    return () => { checkout.clear(); window.removeEventListener("focus", checkout.expire); document.removeEventListener("visibilitychange", checkout.expire); };
  }, [checkout]);
  const pickup = backendEnabled ? routeDraft.pickup.text : demoPickup;
  const dest = backendEnabled ? routeDraft.dest.text : demoDest;
  function setPickup(value: string) { if (backendEnabled) dispatchRoute({ type: "text", field: "pickup", value }); else setDemoPickup(value); }
  function setDest(value: string) { if (backendEnabled) dispatchRoute({ type: "text", field: "dest", value }); else setDemoDest(value); }
  const [estimates] = useState(() => new RideEstimates());
  const priceOnEntry = useRef<number | null>(null);
  const estimateSnapshot = useSyncExternalStore(estimates.subscribe, estimates.snapshot, () => initialEstimate);
  const estimateRoute = pathname === routes.ride || pathname === routes.confirm ? routes.selection : pathname;
  const estimateScope = JSON.stringify([routeDraft.revision, estimateRoute, authSession.generation, authSession.status, authSession.identity?.accountId]);
  const estimate = estimateSnapshot.scope === estimateScope ? estimateSnapshot : initialEstimate;
  useEffect(() => {
    estimates.invalidate(estimateScope);
    window.addEventListener("focus", estimates.expire);
    document.addEventListener("visibilitychange", estimates.expire);
    return () => {
      estimates.invalidate("");
      window.removeEventListener("focus", estimates.expire);
      document.removeEventListener("visibilitychange", estimates.expire);
    };
  }, [estimates, estimateScope]);
  useEffect(() => {
    if (paymentLocked || pathname !== routes.selection) {
      if (estimates.snapshot().status === "loading") estimates.invalidate(estimateScope);
      return;
    }
    if (priceOnEntry.current !== routeDraft.revision) return;
    priceOnEntry.current = null;
    estimates.expire();
    if (backendEnabled && routeReady(routeDraft) && estimates.snapshot().status === "idle") {
      void estimates.load(estimateScope, { pickup: routeDraft.pickup.coordinates!, dropoff: routeDraft.dest.coordinates!, stops: routeDraft.stops ?? [] });
    }
  }, [backendEnabled, estimates, estimateScope, pathname, routeDraft, paymentLocked]);
  function requestPrices() {
    if (!backendEnabled || pathname !== routes.selection || !routeReady(routeDraft)) return;
    if (estimates.snapshot().scope === estimateScope && estimates.snapshot().status === "loading") return;
    void estimates.load(estimateScope, { pickup: routeDraft.pickup.coordinates!, dropoff: routeDraft.dest.coordinates!, stops: routeDraft.stops ?? [] });
  }
  function selectCategory(category: RideCategory) { estimates.select(estimateScope, category); }
  function continueEstimate() {
    const option = estimates.selected(estimateScope), result = estimates.snapshot().result;
    if (paymentLocked || !routeReady(routeDraft) || !option || !result) return;
    try {
      checkout.start({ labels: routeLabels(routeDraft), pickup: routeDraft.pickup.coordinates!, dropoff: routeDraft.dest.coordinates!, stops: routeDraft.stops ?? [], serviceType: "TAXI", vehicleCategory: option.category }, routeDraft.revision, option, result);
      setAuthNext("confirm"); setAuth("login"); go(authSession.status === "authenticated" ? "confirm" : "auth");
    } catch { setNotice("Pokračovanie vyžaduje platnú session s oprávnením CUSTOMER alebo anonymné prihlásenie."); }
  }
  async function login(email: string, password: string) {
    if (checkout.snapshot().status === "login") await checkout.login(email, password);
    else await session.login(email, password);
  }
  function authSuccess() {
    if (!backendEnabled) { setLogged(true); go(authNext); return; }
    if (session.snapshot().status !== "authenticated") return;
    const intent = checkout.snapshot().intent;
    const accountId = session.snapshot().identity?.accountId;
    const recovery = bookingCreation.snapshot().record;
    const newCheckout = intent && intent.accountId === accountId;
    const resumeCheckout = authNext === "rides" && recovery && recovery.accountId === accountId;
    go(newCheckout || resumeCheckout ? "confirm" : authNext === "rides" ? "rides" : "account");
    setAuthNext("account");
  }
  const logged = backendEnabled ? authSession.status === "authenticated" : demoLogged;
  useEffect(() => {
    if (!backendEnabled) return;
    let previousGeneration = session.snapshot().generation;
    let hadIdentity = !!session.snapshot().identity;
    const unsubscribe = session.subscribe(() => {
      const { generation, identity, status } = session.snapshot();
      const hadIntent = !!checkout.snapshot().intent;
      const preserved = checkout.observeSession();
      if (generation !== previousGeneration) {
        previousGeneration = generation;
        estimates.invalidate("");
        priceOnEntry.current = null;
        if (!preserved) reduceRoute({ type: "reset" });
        if (hadIdentity || status === "logging-out") setEmail("");
        hadIdentity = false;
        setPickupNote("");
        setTrip("confirmed"); setReceipt(false); setCancel(false); setNotice("");
        setAccountTab("Osobné údaje");
      } else if (hadIntent && !checkout.snapshot().intent) {
        reduceRoute({ type: "reset" });
      }
      hadIdentity ||= !!identity;
    });
    const disconnect = connectSession();
    const disconnectRealtime = customerRealtime?.connect();
    return () => { disconnectRealtime?.(); unsubscribe(); disconnect(); };
  }, [backendEnabled, estimates, checkout]);
  const authIntent = useRef<string>("login"),
    legalIntent = useRef("Podmienky používania"),
    detailIntent = useRef(false),
    rideIntent = useRef(0);
  const detail = /^\/moje-jazdy\/[1-3]$/.test(pathname),
    selectedRide = detail ? Number(pathname.split("/").at(-1)) - 1 : 0;
  const vehicle = vehicles[car];
  const pastRides = [
    {
      date: "Dnes, 14:32",
      from: pickup,
      to: dest,
      price: vehicle.price,
      category: vehicle.name,
    },
    {
      date: "28. októbra, 08:10",
      from: "Nivy centrum",
      to: "Hlavná stanica",
      price: "8,20",
      category: "TAXIDO",
    },
    {
      date: "25. októbra, 18:45",
      from: "Aupark",
      to: "Hodžovo námestie",
      price: "9,10",
      category: "TAXIDO",
    },
  ];
  const selectedTrip = pastRides[selectedRide];
  function setAuth(value: string) {
    authIntent.current = value;
  }
  function setAuthMode(value: string) {
    authIntent.current = value;
    router.push(authPath(value));
  }
  function setRideStep(value: number) {
    if (backendEnabled && value === 2 && routeReady(routeDraft)) {
      if (pathname === routes.selection) { requestPrices(); return; }
      priceOnEntry.current = routeDraft.revision;
    } else priceOnEntry.current = null;
    router.push(value === 2 ? routes.selection : routes.ride);
  }
  function setLegalTab(value: string) {
    legalIntent.current = value;
    if (page === "legal") router.push(legalPath(value));
  }
  function setSelectedRide(value: number) {
    rideIntent.current = value;
  }
  function setDetail(value: boolean) {
    detailIntent.current = value;
    if (page === "rides")
      router.push(
        value ? routes.rides + "/" + (rideIntent.current + 1) : routes.rides,
        { scroll: false },
      );
  }
  function go(next: Page, option?: string) {
    let target: string = routes.home;
    if (next === "auth") target = authPath(option ?? authIntent.current);
    else if (next === "legal")
      target = legalPath(option ?? legalIntent.current);
    else if (next === "ride")
      target = option === "2" ? routes.selection : routes.ride;
    else if (next === "rides")
      target = detailIntent.current
        ? routes.rides + "/" + (rideIntent.current + 1)
        : routes.rides;
    else target = routes[next];
    if (backendEnabled && next === "ride" && option === "2" && routeReady(routeDraft)) priceOnEntry.current = routeDraft.revision;
    if (backendEnabled && !paymentLocked && target !== pathname) checkout.navigate(target);
    setNotice("");
    if (target !== pathname) router.push(target);
  }
  function navigate(target: string, option?: string) {
    if (target === "auth") setAuthNext("account");
    go(target as Page, option);
  }
  useEffect(() => {
    if (backendEnabled || page !== "active" || trip !== "searching") return;
    const timer = setTimeout(() => setTrip("confirmed"), 1800);
    return () => clearTimeout(timer);
  }, [backendEnabled, page, trip]);
  function downloadReceipt() {
    if (backendEnabled) return;
    const text =
      "TAXIDO — UKÁŽKA ÚČTENKY\n" +
      selectedTrip.date +
      "\n" +
      selectedTrip.from +
      " → " +
      selectedTrip.to +
      "\nKategória: " +
      selectedTrip.category +
      "\nSpolu: " +
      selectedTrip.price +
      " €\nNejde o daňový doklad.";
    const url = URL.createObjectURL(
      new Blob([text], { type: "text/plain;charset=utf-8" }),
    );
    const a = document.createElement("a");
    a.href = url;
    a.download = "TAXIDO-ukazkova-uctenka.txt";
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
  return {
    authSession,
    checkout,
    checkoutState,
    restoreCheckout,
    bookingCreation,
    bookingState,
    paymentLocked,
    setSearchId,
    searchActive: !!searchId && pathname === routes.rides + "/" + searchId,
    login,
    authSuccess,
    backendEnabled,
    routeDraft,
    dispatchRoute,
    estimate,
    requestPrices,
    selectCategory,
    continueEstimate,
    router,
    pathname,
    page,
    auth,
    legalTab,
    rideStep,
    car,
    setCar,
    pickup,
    setPickup,
    dest,
    setDest,
    logged,
    setLogged,
    email,
    setEmail,
    notice,
    setNotice,
    trip,
    setTrip,
    rideTab,
    setRideTab,
    detail,
    setDetail,
    receipt,
    setReceipt,
    accountTab,
    setAccountTab,
    query,
    setQuery,
    support,
    setSupport,
    register,
    setRegister,
    driverSent,
    setDriverSent,
    cancel,
    setCancel,
    authNext,
    setAuthNext,
    payment,
    setPayment,
    pickupNote,
    setPickupNote,
    vehicle,
    pastRides,
    selectedTrip,
    selectedRide,
    setSelectedRide,
    setAuth,
    setAuthMode,
    setRideStep,
    setLegalTab,
    go,
    navigate,
    downloadReceipt,
  };
}
type Experience = ReturnType<typeof useExperienceState>;
const Context = createContext<Experience | null>(null);
export function ExperienceProvider({
  children,
}: {
  children: React.ReactNode;
}) {
  const state = useExperienceState();
  return <Context.Provider value={state}>{children}</Context.Provider>;
}
export function useExperience() {
  const value = useContext(Context);
  if (!value) throw new Error("ExperienceProvider is required");
  return value;
}
