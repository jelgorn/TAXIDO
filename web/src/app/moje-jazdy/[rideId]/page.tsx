import { notFound } from "next/navigation";
import { PageHeading } from "@/components/layout/PageHeading";
import { RidesScreen } from "@/features/screens/RidesScreen";
import { BookingDetailScreen } from "@/features/booking/BookingDetailScreen";
import { uuid } from "@/lib/api/bookings";
export const metadata = { title: "Detail jazdy" };
export default async function Page({
  params,
}: {
  params: Promise<{ rideId: string }>;
}) {
  const { rideId } = await params;
  if (uuid(rideId)) return <BookingDetailScreen key={rideId} id={rideId} />;
  if (process.env.NEXT_PUBLIC_BACKEND_ENABLED === "true" || !["1", "2", "3"].includes(rideId)) notFound();
  return (
    <>
      <PageHeading page="rides" />
      <RidesScreen />
    </>
  );
}
