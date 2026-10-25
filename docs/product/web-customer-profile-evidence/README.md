# I04 — Evidencia zákazníckeho profilu

26. 10. 2026, `dev`. Screenshoty pochádzajú z lokálneho produkčného Vite buildu v headless Edge/Playwright s explicitnými syntetickými HTTP fixtures. Neobsahujú reálny profil ani Google credentials.

| Zobrazenie | Screenshot |
|---|---|
| Existujúci profil, desktop 1440 px, light | [PNG](profile-1440-light.png) |
| Existujúci profil, desktop 1440 px, dark | [PNG](profile-1440-dark.png) |
| Existujúci profil, mobil 375 px, light | [PNG](profile-375-light.png) |
| Existujúci profil, mobil 375 px, dark | [PNG](profile-375-dark.png) |
| Vytvorenie profilu, mobil 375 px, light | [PNG](profile-create-375-light.png) |
| E.164 validácia a focus, desktop light | [PNG](profile-validation-desktop-light.png) |

Automatické Axe kontroly prebiehajú aj pri 320 a 768 px v oboch témach; všetkých osem kombinácií kontroluje klávesnicu a 200 % text bez horizontálneho overflow. Screenshoty nie sú dôkazom reálneho Customers backend E2E ani manuálneho screen reader auditu. Kompletné výsledky a reprodukovateľné príkazy sú v [implementačnom reporte](../web-customer-profile.md#overenie).
