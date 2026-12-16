# ADR-006 — Google Routes a Matrix

| Pole | Hodnota |
|---|---|
| type | ADR |
| status | CURRENT |
| decision | ACCEPTED |
| owner | Vlastník TAXIDO |
| scope | Cestné metriky, ETA, hranice testovania |
| checked_at | 2026-12-16 |
| checked_ref | 60762a0241516de28c579eb96ce648c832ee3963 + #127 WIP |
| sources | [Rozhodnutie vlastníka z 16. 12. 2026](https://github.com/jelgorn/TAXIDO/issues/127), [poradie brán](https://github.com/jelgorn/TAXIDO/issues/126) |

## Problém

Testy potrebujú opakovateľné odpovede bez spotreby platených služieb. Druhý
routing vyžadoval vlastný graf a prevádzku. Ručné meranie menilo pôvod ceny.

## Rozhodnutie a dôsledky

Google Routes poskytuje cestné metriky. Cenu počíta TAXIDO podľa [tarify](../product/google-routes-pricing.md).
[PostGIS](adr-003-postgis-automatic-dispatch.md) vyberá kandidátov pred Matrix.
Pri výpadku sa nenahrádzajú metriky ani ETA. Nedostupnosť môže zabrániť ponuke.
Predvolená aktivácia zostáva vypnutá a živý OWNED quote blokuje [#69](https://github.com/jelgorn/TAXIDO/issues/69)
pred rezerváciou a HTTP. Historické snapshoty a migrácie ostávajú zachované.

[Offline CARD](../product/full-ride-integration.md#offline-ride-83a) používa lokálne odpovede
Routes, Matrix a GoPay iba z testovacích zdrojov. Výsledok nepreukazuje kvalitu
živých dát, oprávnenia, kapacitu ani pripravenosť na nasadenie.
