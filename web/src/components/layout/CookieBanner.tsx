"use client";
import { useRouter } from "next/navigation";
import { CookieNotice } from "@/components/design/CookieNotice";
import { routes } from "@/lib/routes";
export function CookieBanner() {
  const router = useRouter();
  return <CookieNotice onDetails={() => router.push(routes.cookies)} />;
}
