export type Page =
  | "home"
  | "ride"
  | "confirm"
  | "auth"
  | "active"
  | "rides"
  | "account"
  | "driver"
  | "help"
  | "legal";
export type AuthMode = "login" | "register" | "verify" | "reset" | "newpass";
export const routes = {
  home: "/",
  ride: "/jazda",
  selection: "/jazda/vyber",
  confirm: "/jazda/potvrdenie",
  login: "/prihlasenie",
  register: "/registracia",
  verify: "/overenie-emailu",
  reset: "/obnova-hesla",
  newpass: "/nove-heslo",
  active: "/aktivna-jazda",
  rides: "/moje-jazdy",
  account: "/ucet",
  driver: "/pre-vodicov",
  help: "/pomoc",
  legal: "/pravne",
  privacy: "/pravne/sukromie",
  cookies: "/pravne/cookies",
} as const;
export const names: Record<Page, string> = {
  home: "Úvod",
  ride: "Výber jazdy",
  confirm: "Potvrdenie objednávky",
  auth: "Prihlásenie",
  active: "Aktívna jazda",
  rides: "Moje jazdy",
  account: "Môj účet",
  driver: "Jazdiť s TAXIDO",
  help: "Pomoc a podpora",
  legal: "Právne informácie",
};
export function pageForPath(path: string): Page {
  if (path === routes.home) return "home";
  if (path === routes.confirm) return "confirm";
  if (path.startsWith("/jazda")) return "ride";
  if (authPaths.includes(path)) return "auth";
  if (path.startsWith(routes.rides)) return "rides";
  if (path.startsWith(routes.legal)) return "legal";
  return (
    (
      {
        [routes.active]: "active",
        [routes.account]: "account",
        [routes.driver]: "driver",
        [routes.help]: "help",
      } as Record<string, Page>
    )[path] ?? "home"
  );
}
const authPaths: string[] = [
  routes.login,
  routes.register,
  routes.verify,
  routes.reset,
  routes.newpass,
];
export function authForPath(path: string): AuthMode {
  return (
    (
      {
        [routes.register]: "register",
        [routes.verify]: "verify",
        [routes.reset]: "reset",
        [routes.newpass]: "newpass",
      } as Record<string, AuthMode>
    )[path] ?? "login"
  );
}
export function authPath(mode: string): string {
  return (
    (
      {
        login: routes.login,
        register: routes.register,
        verify: routes.verify,
        reset: routes.reset,
        newpass: routes.newpass,
      } as Record<string, string>
    )[mode] ?? routes.login
  );
}
export function legalForPath(path: string) {
  return path === routes.cookies
    ? "Cookies"
    : path === routes.privacy
      ? "Ochrana osobných údajov"
      : "Podmienky používania";
}
export function legalPath(tab: string) {
  return tab === "Cookies"
    ? routes.cookies
    : tab === "Ochrana osobných údajov"
      ? routes.privacy
      : routes.legal;
}
