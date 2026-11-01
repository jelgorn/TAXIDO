"use client";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { Checkout } from "@/components/design/Checkout";
export function ConfirmScreen() {
  const {
    pickup,
    dest,
    car,
    payment,
    setPayment,
    pickupNote,
    setPickupNote,
    logged,
    go,
    setAuthNext,
    setAuth,
    setTrip,
  } = useExperience();
  return (
    <Checkout
      pickup={pickup}
      dest={dest}
      car={car}
      payment={payment}
      setPayment={setPayment}
      pickupNote={pickupNote}
      setPickupNote={setPickupNote}
      logged={logged}
      onStep={(n) => {
        if (n !== 3) go("ride", String(n));
      }}
      onConfirm={() => {
        if (!logged) {
          setAuthNext("confirm");
          setAuth("login");
          go("auth");
        } else {
          setTrip("searching");
          go("active");
        }
      }}
    />
  );
}
