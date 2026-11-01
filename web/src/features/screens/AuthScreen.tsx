"use client";
import { useExperience } from "@/features/experience/ExperienceProvider";
import { session } from "@/lib/api/session";
import { AuthPanel } from "@/components/design/AuthPanel";
export function AuthScreen() {
  const { auth, setAuthMode, email, setEmail, setLogged, go, authNext } =
    useExperience();
  return (
    <AuthPanel
      mode={auth}
      setMode={setAuthMode}
      email={email}
      setEmail={setEmail}
      onSuccess={() => {
        if (process.env.NEXT_PUBLIC_BACKEND_ENABLED === "true") {
          if (session.snapshot().status !== "authenticated") return;
        } else setLogged(true);
        go(authNext);
      }}
      onBack={() => go("ride")}
      onLegal={() => go("legal", "Podmienky používania")}
    />
  );
}
