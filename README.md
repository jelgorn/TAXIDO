# TAXIDO 1.0

Monorepo taxislužby: jeden Spring Boot modulárny monolit, Next.js zákaznícky web a dve nezávislé Android
aplikácie. Nejde o schválenie produkčnej prevádzky; aktuálny stav a gates sú v [docs/STATUS.md](docs/STATUS.md).

| Adresár | Obsah |
|---|---|
| [backend/](backend/README.md) | Java 21 / Spring Boot 4.1.2, Maven, PostgreSQL 17 + PostGIS, Flyway |
| [web/](web/README.md) | Next.js / React / TypeScript, cookie + CSRF auth |
| `mobile/customer-android/` | Zákaznícka Kotlin/Compose aplikácia (`eu.taxido.customer`) |
| [mobile/driver-android/](mobile/driver-android/README.md) | Vodičská Kotlin/Compose aplikácia (`eu.taxido.mobile`) |
| `ops/staging/` | Preflight, kandidát, deploy a Sandbox nástroje |
| [docs/](docs/README.md) | Architektúra, produkt, prevádzka, rozhodnutia |

## Lokálny vývoj

Predpoklady: JDK 21, Docker Desktop (Linux engine), PowerShell 7, Node 24.15+ a Android SDK.

```powershell
./dev.ps1                  # backend, web a lokálna DB; vyžaduje lokálne kľúče mimo Git
```

```powershell
./test.ps1 -Suite All      # Backend | Web | Android | Load
```

Izolované demo bez živých providerov: `backend/demo/Run-Demo.ps1` ([návod](docs/demo/README.md)).
Android projekty sa otvárajú samostatne v Android Studiu. Git a CI: [workflow](docs/development/workflow.md).
