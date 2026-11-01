"use client";
import { createContext, useContext, useEffect, useRef, useState } from "react";
import { usePathname, useRouter } from "next/navigation";
import { spring } from "@/lib/api/client";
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
function useExperienceState() {
  const router = useRouter(),
    pathname = usePathname(),
    page = pageForPath(pathname),
    auth = authForPath(pathname),
    legalTab = legalForPath(pathname),
    rideStep = pathname === routes.selection ? 2 : 1;
  const [car, setCar] = useState(0),
    [pickup, setPickup] = useState("Hodžovo námestie"),
    [dest, setDest] = useState("Eurovea"),
    [logged, setLogged] = useState(false),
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
    [payment, setPayment] = useState("Platobná karta · ukážka"),
    [pickupNote, setPickupNote] = useState("Hlavný vstup pri námestí");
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
    setNotice("");
    if (target !== pathname) router.push(target);
  }
  function navigate(target: string, option?: string) {
    if (target === "auth") setAuthNext("account");
    go(target as Page, option);
  }
  useEffect(() => {
    if (page !== "active" || trip !== "searching") return;
    const timer = setTimeout(() => setTrip("confirmed"), 1800);
    return () => clearTimeout(timer);
  }, [page, trip]);
  useEffect(() => {
    if (process.env.NEXT_PUBLIC_BACKEND_ENABLED !== "true") return;
    let active = true;
    spring
      .restore()
      .then((identity) => {
        if (active) {
          setLogged(!!identity);
          if (identity) setEmail(identity.email);
        }
      })
      .catch(() => {
        if (active) setLogged(false);
      });
    return () => {
      active = false;
    };
  }, []);
  function downloadReceipt() {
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
