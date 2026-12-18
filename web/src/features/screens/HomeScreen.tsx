"use client";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { RealRideScreen } from "./RideScreen";
import { TaxidoLanding } from "@/components/design/TaxidoLanding";
export function HomeScreen() {
  const { setPickup, setDest, go, backendEnabled, logged } = useExperience();
  return (
    <TaxidoLanding
      backendEnabled={backendEnabled}
      logged={logged}
      booking={backendEnabled ? <RealRideScreen landing /> : undefined}
      onRoute={(from, to) => {
        setPickup(from);
        setDest(to);
        go("ride", backendEnabled ? "1" : "2");
      }}
    />
  );
}
