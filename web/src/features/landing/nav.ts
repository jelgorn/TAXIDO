import { routes } from "@/lib/routes";
import { bugReportMail, supportMail } from "@/lib/support";

export type Go = (target: Target) => void;

const driverRequest = routes.driver + "#driver-registration";

// Destinations of the landing controls. "#id" scrolls within the landing page.
export const targets = {
  objednat: routes.ride,
  "registracia-vodica": driverRequest,
  "pre-cestujucich": "#cesta",
  "pre-vodicov": routes.driver,
  "ako-to-funguje": "#cesta",
  vozidla: "#vozidla",
  customer: "#aplikacie",
  driver: "#aplikacia-vodic",
  aplikacie: "#aplikacie",
  dostupnost: "#dostupnost",
  pomoc: routes.help,
  kontakt: supportMail("TAXIDO – podpora"),
  problem: bugReportMail,
  "odstranenie-uctu": supportMail("TAXIDO – odstránenie účtu"),
  pravne: routes.legal,
  sukromie: routes.privacy,
  cookies: routes.cookies,
  login: routes.login,
  account: routes.account,
  history: routes.rides,
  active: routes.active,
  home: routes.home,
} as const;
export type Target = keyof typeof targets;

export const directory: [string, [string, Target][]][] = [
  ["Cestovanie", [["Objednať jazdu", "objednat"], ["Aktívna jazda", "active"], ["Pre cestujúcich", "pre-cestujucich"], ["TAXIDO Customer", "customer"], ["Kategórie vozidiel", "vozidla"], ["Dostupnosť služby", "dostupnost"]]],
  ["Partnerstvo", [["Pre vodičov", "pre-vodicov"], ["Registrácia vodiča", "registracia-vodica"], ["TAXIDO Driver", "driver"]]],
  ["Podpora", [["Centrum pomoci", "pomoc"], ["Kontakt", "kontakt"], ["Nahlásiť problém", "problem"], ["Podmienky používania", "pravne"], ["Ochrana súkromia", "sukromie"], ["Cookies", "cookies"], ["Odstránenie účtu", "odstranenie-uctu"]]],
];
