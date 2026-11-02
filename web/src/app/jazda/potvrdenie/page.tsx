import { ConfirmScreen } from "@/features/screens/ConfirmScreen";
import { PageHeading } from "@/components/layout/PageHeading";
export const metadata = { title: process.env.NEXT_PUBLIC_BACKEND_ENABLED === "true" ? "Overenie ceny" : "Potvrdenie a platba" };
export default function Page() {
  return (
    <>
      <PageHeading page="confirm" rideStep={1} city={true} />
      <ConfirmScreen />
    </>
  );
}
