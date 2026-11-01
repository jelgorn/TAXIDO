import { DriverScreen } from "@/features/screens/DriverScreen";
import { PageHeading } from "@/components/layout/PageHeading";
export const metadata = { title: "Jazdiť s TAXIDO" };
export default function Page() {
  return (
    <>
      <PageHeading page="driver" rideStep={1} city={false} />
      <DriverScreen />
    </>
  );
}
