"use client";
import { useRouter } from "next/navigation";
import {
  CookieNotice,
  openCookieNotice,
} from "@/components/design/CookieNotice";
import { routes } from "@/lib/routes";
export function CookieBanner() {
  const router = useRouter();
  return <CookieNotice onDetails={() => router.push(routes.cookies)} />;
}
export function CookieBannerButton() {
  return (
    <button
      className="textbtn privacy-settings-trigger"
      onClick={openCookieNotice}
    >
      Cookie banner
    </button>
  );
}
