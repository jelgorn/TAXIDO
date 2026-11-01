import { ActiveScreen } from "@/features/screens/ActiveScreen";
import { PageHeading } from "@/components/layout/PageHeading";
export const metadata = { title: "Aktívna jazda" };
export default function Page() {
  return (
    <>
      <PageHeading page="active" rideStep={1} city={true} />
      <ActiveScreen />
    </>
  );
}
