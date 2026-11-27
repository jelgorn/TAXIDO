import { AuthScreen } from "@/features/screens/AuthScreen";
export const metadata = { title: "Nové heslo", referrer: "no-referrer" as const, robots: { index: false, follow: false } };
export default function Page() {
  return (
    <>
      <AuthScreen />
    </>
  );
}
