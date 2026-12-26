import { notFound } from "next/navigation";
import { connection } from "next/server";
import { OperationsPanel } from "@/features/operations/OperationsPanel";

export const metadata = { title: "Operations", robots: { index: false, follow: false } };
/** Off by default. Access is enforced by the backend's ADMIN role on every request, not by this page. */
export default async function Page() {
  await connection();
  if (process.env.TAXIDO_OPERATIONS_PANEL !== "true") notFound();
  return <OperationsPanel />;
}
