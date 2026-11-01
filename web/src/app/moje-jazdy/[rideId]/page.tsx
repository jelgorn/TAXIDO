import { notFound } from "next/navigation";
import { PageHeading } from "@/components/layout/PageHeading";
import { RidesScreen } from "@/features/screens/RidesScreen";
export const metadata = { title: "Detail jazdy" };
export default async function Page({
  params,
}: {
  params: Promise<{ rideId: string }>;
}) {
  const { rideId } = await params;
  if (!["1", "2", "3"].includes(rideId)) notFound();
  return (
    <>
      <PageHeading page="rides" />
      <RidesScreen />
    </>
  );
}
