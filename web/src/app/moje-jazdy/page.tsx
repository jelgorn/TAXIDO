import { RidesScreen } from "@/features/screens/RidesScreen";
import { PageHeading } from "@/components/layout/PageHeading";
export const metadata = { title: "Moje jazdy" };
export default function Page() {
  return (
    <>
      <PageHeading page="rides" rideStep={1} city={process.env.NEXT_PUBLIC_BACKEND_ENABLED !== "true"} />
      <RidesScreen />
    </>
  );
}
