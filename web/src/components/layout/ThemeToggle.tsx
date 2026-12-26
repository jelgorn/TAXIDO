"use client";
import { flushSync } from "react-dom";
import { Moon, Sun } from "@phosphor-icons/react";
import { toggleNight, useNight } from "@/lib/theme";

export function ThemeToggle({ className }: { className: string }) {
  const night = useNight();
  function toggle() {
    if (!document.startViewTransition || matchMedia("(prefers-reduced-motion: reduce)").matches) toggleNight();
    else void document.startViewTransition(() => flushSync(toggleNight)).ready.catch(() => undefined);
  }
  return (
    <button type="button" className={className} aria-label={night ? "Svetlý režim" : "Tmavý režim"} onClick={toggle}>
      {night ? <Sun /> : <Moon />}
    </button>
  );
}
