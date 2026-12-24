import { useSyncExternalStore } from "react";

// Kept for the browser session only; nothing is written to storage.
let night = false;
const listeners = new Set<() => void>();
const subscribe = (listener: () => void) => {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
};

export function useNight() {
  return useSyncExternalStore(subscribe, () => night, () => false);
}

/** The .dark class on <html> switches the color tokens of every page. */
export function toggleNight() {
  night = !night;
  document.documentElement.classList.toggle("dark", night);
  listeners.forEach(listener => listener());
}
