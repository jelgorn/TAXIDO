import type { Metadata } from "next";
import "./globals.css";
import "../styles/NavArt.css";
import "../styles/RouteContact.css";
import "../styles/RouteProvider.css";
import "../styles/ConsentAuth.css";
import "../styles/Taxido.css";
import "../styles/Refinements.css";
import "../styles/BookingFlow.css";
import "../styles/Polish.css";
import "../styles/TAXIDOBratislava.css";
import "../styles/Refined.css";
import "../styles/CustomerExperience.css";
import "../styles/RouteAddress.css";
import "../styles/Feedback.css";
import "../styles/PaymentMotion.css";

import { ExperienceProvider } from "@/features/experience/ExperienceProvider";
import { TaxidoFrame } from "@/components/layout/TaxidoFrame";
import { SiteFooter } from "@/components/layout/SiteFooter";
import { CookieBanner } from "@/components/layout/CookieBanner";
export const metadata: Metadata = {
  title: { default: "TAXIDO", template: "%s — TAXIDO" },
  icons: { icon: "/assets/5fef80d076cbb52be79304e8.png" },
  description: "Vaše mesto. Vaša jazda.",
};
export default function RootLayout({
  children,
}: {
  children: React.ReactNode;
}) {
  return (
    <html lang="sk">
      <head>
        <link
          rel="preload"
          as="font"
          href="/assets/f43f1c7780d69792278f04b1.ttf"
          type="font/ttf"
          crossOrigin="anonymous"
        />
      </head>
      <body>
        <ExperienceProvider>
          <CookieBanner />
          <TaxidoFrame footer={<SiteFooter />}>{process.env.NEXT_PUBLIC_LOCAL_DEMO === "true" && <p className="demo-notice" role="status">Demo režim – bez skutočných platieb.</p>}{children}</TaxidoFrame>
        </ExperienceProvider>
      </body>
    </html>
  );
}
