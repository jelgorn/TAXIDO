"use client";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { TaxidoLanding } from "@/components/design/TaxidoLanding";
export function HomeScreen() {
  const { setPickup, setDest, go, backendEnabled } = useExperience();
  return (
    <TaxidoLanding
      onRoute={(from, to) => {
        setPickup(from);
        setDest(to);
        go("ride", backendEnabled ? "1" : "2");
      }}
    />
  );
}
