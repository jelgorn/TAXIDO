import { HelpScreen } from "@/features/screens/HelpScreen";
import { PageHeading } from "@/components/layout/PageHeading";
export const metadata = { title: "Pomoc a podpora" };
export default function Page() {
  return (
    <>
      <PageHeading page="help" rideStep={1} city={false} />
      <HelpScreen />
    </>
  );
}
