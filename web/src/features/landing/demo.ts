import { routes } from "./bratislava.json";

export const cars = [
  { name: "Comfort", description: "Na každodenné cesty", image: "comfort", rate: 1 },
  { name: "Business", description: "Na pracovné stretnutia", image: "business", rate: 1.35 },
  { name: "First Class", description: "Na výnimočné príležitosti", image: "first-class", rate: 1.9 },
  { name: "XXL", description: "Pre skupiny a batožinu", image: "xxl", rate: 1.6 },
];

export const places = [
  { name: "Aupark", street: "Einsteinova 18", x: 26, y: 77 },
  { name: "Staré Mesto", street: "Hodžovo námestie", x: 39, y: 37 },
  { name: "Eurovea", street: "Pribinova 8", x: 61, y: 50 },
  { name: "Hlavná stanica", street: "Námestie Franza Liszta", x: 34, y: 19 },
  { name: "Letisko Bratislava", street: "Ivanská cesta", x: 84, y: 24 },
  { name: "Nivy", street: "Mlynské nivy 5", x: 65, y: 35 },
  { name: "Bratislavský hrad", street: "Zámocká", x: 19, y: 46 },
];

export type Trip = { from: number; to: number; car: number; alternate: boolean };
export const initial: Trip = { from: 0, to: 1, car: 0, alternate: false };
export const cityTrips = [
  { from: 2, to: 5, alternate: false },
  { from: 5, to: 2, alternate: false },
];
export function cityRoute({ from, to }: Trip) {
  const index = cityTrips.findIndex((t) => t.from === from && t.to === to);
  return index < 0 ? undefined : routes[index];
}

export function estimate(trip: Trip) {
  const { from, to, car, alternate } = trip;
  const a = places[from],
    b = places[to];
  const route = cityRoute(trip);
  const km = route ? route.meters / 1000 : Math.hypot(a.x - b.x, a.y - b.y) * (alternate ? 0.15 : 0.12);
  return {
    distance: km.toFixed(1).replace(".", ",") + " km",
    time: Math.ceil(4 + km * (alternate ? 2.4 : 2)) + " min",
    price: ((3 + km) * cars[car].rate).toFixed(2).replace(".", ",") + " €",
  };
}
