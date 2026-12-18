"use client";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { routeReady } from "@/features/route/draft";
import { AuthPanel } from "@/components/design/AuthPanel";
export function AuthScreen() {
  const { auth, setAuthMode, email, setEmail, go, login, authSuccess, backendEnabled, routeDraft } =
    useExperience();
  return (
    <AuthPanel
      continueRide={backendEnabled && routeReady(routeDraft)}
      mode={auth}
      setMode={setAuthMode}
      email={email}
      setEmail={setEmail}
      onLogin={login}
      onSuccess={authSuccess}
      onBack={() => go("ride")}
      onLegal={() => go("legal", "Podmienky používania")}
    />
  );
}
