import { ConfirmScreen } from "@/features/screens/ConfirmScreen";
import { PageHeading } from "@/components/layout/PageHeading";
export const metadata = { title: "Potvrdenie a platba" };
export default function Page() {
  return (
    <>
      <PageHeading page="confirm" rideStep={1} city={true} />
      <ConfirmScreen />
    </>
  );
}
