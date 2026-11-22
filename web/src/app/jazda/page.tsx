import { RideScreen } from "@/features/screens/RideScreen";
import { PageHeading } from "@/components/layout/PageHeading";
export const metadata = { title: "Výber jazdy" };
export default function Page() {
  return (
    <>
      <PageHeading page="ride" rideStep={1} city={true} />
      <RideScreen />
    </>
  );
}
