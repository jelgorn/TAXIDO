import { AccountScreen } from "@/features/screens/AccountScreen";
import { PageHeading } from "@/components/layout/PageHeading";
export const metadata = { title: "Môj účet" };
export default function Page() {
  return (
    <>
      <PageHeading page="account" rideStep={1} city={false} />
      <AccountScreen />
    </>
  );
}
