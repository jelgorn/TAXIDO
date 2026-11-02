"use client";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { AuthPanel } from "@/components/design/AuthPanel";
export function AuthScreen() {
  const { auth, setAuthMode, email, setEmail, go, login, authSuccess } =
    useExperience();
  return (
    <AuthPanel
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
