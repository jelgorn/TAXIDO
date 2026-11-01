"use client";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { RidePicker } from "@/components/design/RidePicker";
import { RouteMap } from "@/components/design/RouteMap";
export function RideScreen() {
  const {
    pickup,
    dest,
    setPickup,
    setDest,
    car,
    setCar,
    go,
    rideStep,
    setRideStep,
  } = useExperience();
  return (
    <RidePicker
      pickup={pickup}
      dest={dest}
      setPickup={setPickup}
      setDest={setDest}
      car={car}
      setCar={setCar}
      onContinue={() => go("confirm")}
      map={<RouteMap />}
      step={rideStep}
      onStepChange={setRideStep}
    />
  );
}
