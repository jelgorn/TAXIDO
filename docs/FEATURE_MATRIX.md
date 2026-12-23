# Schopnosti TAXIDO

Čo je implementované a kedy sa to zapína. Overenie vlastní [STATUS](STATUS.md). Implementáciu určuje kód a
migrácie; predvolené hodnoty v `backend/src/main/resources/application.yaml`.

Komponenty: **BE** backend, **DB** migrácie, **WEB** Next.js, **CA** Customer Android, **DA** Driver Android.

| Schopnosť | Komponenty | Stav a aktivácia |
|---|---|---|
| Heslová registrácia, overenie e-mailu, obnova hesla, session/refresh/logout, roly | BE, DB, WEB, CA, DA | Zapnuté; e-mail cez SMTP opt-in |
| Google OIDC prihlásenie | BE, DB, WEB | Opt-in |
| Profil zákazníka; profil, vozidlo a presence vodiča; onboarding a fleet správa | BE, DB, WEB, CA, DA | Zapnuté v uvedenom owner rozsahu |
| Verzované tarify a serverová cenová ponuka (quote) | BE, DB, WEB, CA | Opt-in; bez schválenej tarify sa neúčtuje |
| Anonymné odhady pre štyri kategórie | BE, WEB, CA | Predvolene OFF |
| Jazda A → B (bez medzizastávok), booking, storno, história, hodnotenie | BE, DB, WEB, CA, DA | Zapnuté; CARD-only, CASH len historické čítanie |
| Automatický sekvenčný dispatch, ponuky, kapacita, expirácie | BE, DB, DA | Predvolene OFF (workery a flagy) |
| PostGIS/GiST vyhľadávanie a zóny | BE, DB | PostGIS povinný; zóny OFF |
| ARRIVE/START/COMPLETE, ABORTED, geofence s manuálnou výnimkou, recovery | BE, DB, DA | S dispatchom |
| Durable GoPay v3 (autorizácia, capture, void, refund, recovery, denné limity) | BE, DB, WEB, CA | OFF; produkcia OFF |
| Sandbox zárobky vodiča (nevyplatiteľné) a historický DEMO ledger | BE, DB, DA | OFF |
| Realtime: outbox, SSE, snapshot, polling fallback | BE, DB, WEB, CA, DA | Zber a SSE OFF; release klienti false |
| Poloha vodiča, ride tracking a jeho zobrazenie zákazníkovi | BE, DB, WEB, CA, DA | Opt-in; Customer/Web tracking OFF predvolene |
| Google Routes/Matrix/Maps/Places/Navigation | BE, WEB, CA, DA | OFF bez kľúča; Places booking má samostatnú schvaľovaciu bránu |
| Push (FCM): registrácia zariadení a outbox | BE, DB, CA, DA | OFF |
| Google usage budget (strop platených volaní) | BE | Platené volania OFF predvolene |
| Výplaty, peňaženka, promo, chat, notification inbox, plánované rezervácie | — | Nie sú |
| KMP / iOS | — | Plánované, ON HOLD |
