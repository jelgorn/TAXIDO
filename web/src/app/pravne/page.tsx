import { LegalScreen } from "@/features/screens/LegalScreen";
import { PageHeading } from "@/components/layout/PageHeading";
export const metadata = { title: "Právne informácie" };
export default function Page() {
  return (
    <>
      <PageHeading page="legal" rideStep={1} city={true} />
      <LegalScreen />
    </>
  );
}
