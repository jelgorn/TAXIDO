# Etapa 1 – report overenia

Dátum: **24. 10. 2026**. Projektový aj Git root:
`C:/Users/Sebastián Šatan/source/repos/TAXIDO1.0`.

## Vytvorený základ

Samostatný backend `eu.taxido:taxido-backend:0.1.0-SNAPSHOT`, MVC, Security, JPA/Hibernate,
Actuator, Flyway a PostgreSQL. Iba technická tabuľka a jej JPA mapovanie; žiadne doménové moduly,
API controllery, používateľské účty ani autentifikačný systém.

```text
backend/
  .env.example
  .mvn/wrapper/maven-wrapper.properties
  mvnw
  mvnw.cmd
  pom.xml
  compose.yaml
  README.md
  verification.md
  docker/postgres/
    00-bootstrap.sh
    bootstrap.sql
  src/main/java/eu/taxido/backend/
    TaxidoApplication.java
    configuration/SecurityConfiguration.java
    infrastructure/metadata/ApplicationMetadata.java
  src/main/resources/
    application.yaml
    application-local.yaml
    db/migration/V1__create_application_metadata.sql
  src/test/java/eu/taxido/backend/BootstrapIntegrationTest.java
  src/test/resources/application-test.yaml
```

V koreni pribudli `.gitignore` a `.gitattributes`. Ignorované lokálne artefakty:
`backend/.env` s náhodnými lokálnymi heslami a `backend/target/` s buildom a reportmi.
Prázdny backend `.gitkeep` bol odstránený po vytvorení skutočných súborov.

## Skutočne použité verzie

Verzie knižníc overené resolved Maven dependency tree, PostgreSQL aj bežiacim serverom.

| Technológia | Verzia |
|---|---|
| Java | Eclipse Temurin 21.0.10+7, compiler release 21 |
| Spring Boot | 4.1.2 |
| Spring MVC / Framework | 7.0.10 |
| Spring Security | 7.1.2 |
| Hibernate ORM | 7.4.13.Final |
| Maven / Wrapper | 3.9.12 / 3.3.4 (only-script) |
| PostgreSQL | 17.11, image `postgres:17.11-alpine` |
| PostgreSQL JDBC | 42.7.14 |
| Flyway | 12.4.0, vrátane PostgreSQL modulu a Maven pluginu |
| JUnit Jupiter | 6.0.3 |
| Testcontainers | 2.0.5 |
| Embedded Tomcat | 11.0.27 |
| Docker Engine / Compose | 28.0.1 / 2.33.1-desktop.1 |

Závislosti riadi Spring Boot 4.1.2 parent/BOM. Flyway plugin a jeho driver používajú rovnaké
version properties; Maven Wrapper a PostgreSQL image sú pripnuté samostatne.

## Výsledky vykonaných kontrol

| Kontrola | Výsledok a dôkaz |
|---|---|
| Windows Maven Wrapper + `verify` | **BUILD SUCCESS**, spustiteľný JAR vytvorený v target/ |
| JUnit/Testcontainers | **22 vykonaných, 22 úspešných, 0 failures, 0 errors, 0 skipped** |
| Izolácia testov | Nový PostgreSQL kontajner, náhodný port/heslá, bez lokálneho `.env` a bez legacy pripojení |
| Compose validácia a štart | `config --quiet`, potom `up -d --wait`; kontajner healthy, port iba `127.0.0.1:55432` |
| Samostatná Flyway V1 | `-Pmigration flyway:migrate flyway:validate` úspešné; história `version=1`, `installed_by=taxido_migration`, `success=true` |
| Opakované Flyway migrate | Schéma up to date, žiadna ďalšia migrácia/duplicitný V1 záznam; validate prešla |
| Checksum regresia | Upravená kópia V1 vo fresh test temp adresári dostala CHECKSUM_MISMATCH; pôvodné SQL a história zostali nedotknuté |
| Runtime práva | Kontext používa `current_user=taxido_app`; INSERT/SELECT/UPDATE/DELETE metadát úspešné |
| Odmietnuté oprávnenia | CREATE v taxido/public, CREATE SCHEMA/TEMP, ALTER, DROP, TRUNCATE, čítanie Flyway histórie a SET ROLE migration skončili SQLSTATE 42501 |
| Štart kontextu | Úspešný runtime účet, Hibernate validate; žiadny runtime Flyway bean |
| Samostatný JAR | Úspešný štart local profilu na `127.0.0.1:8081`, iba s runtime prihlasovacími údajmi |
| Verejný health | V integračnom teste aj na samostatnom JAR: GET `/actuator/health` → 200 a iba `{"status":"UP"}` |
| Chránené HTTP | Test aj JAR: GET `/api/v1/bookings`, `/actuator/env`, `/actuator/beans`, `/actuator/health/db`, `/login` → 401; žiadny login redirect ani session cookie |
| Management obmedzenia | Test navyše overil `/actuator` a `/actuator/configprops`; vystavený je len health |
| Tajomstvá | `.env` je ignorovaný Gitom; šablóna má prázdne heslá. Do zdrojov ani dokumentácie sa heslá nevložili |
| Architektonické dokumenty | SHA-256 všetkých štyroch existujúcich docs/migration dokumentov sa zhodujú s hodnotami pred implementáciou |

Súbory dôkazov v lokálnom ignorovanom `target/`: `verify.log`, `dependency-versions.txt`,
`runtime-smoke.log`, `surefire-reports/TEST-eu.taxido.backend.BootstrapIntegrationTest.xml`.
Test nevytvára Booking endpoint; požiadavka na túto cestu overuje predvolenú ochranu ešte pred routingom.

## Lokálna JVM odchýlka a hranice overenia

Prvý HTTP štart v tomto Windows prostredí zlyhal v JDK `PipeImpl` / `UnixDomainSockets.connect0`
pri vytváraní NIO loopback spojenia. Pri úspešnom finálnom `verify` a samostatnom JAR sa použilo
`-Djdk.net.unixdomain.tmpdir=<krátka cesta backendu>/target/nio`. Minimálny Java Selector probe
potvrdil funkčnosť tejto cesty. Reprodukcia a presné PowerShell príkazy sú v README.
Globálne nastavenia OS/JDK sa nemenili; príčina prostredia sa neoznačuje za vyriešenú na úrovni OS.

Prvý HTTP test tiež zachytil automaticky pridané probe skupiny v health odpovedi; konfigurácia
ich vypla a finálny test overuje presný minimálny payload. Finálny report vyššie uvádza až úspešný beh.

Všetky požadované lokálne kontroly boli vykonané s reálnym PostgreSQL a Dockerom.
POSIX wrapper sa v Linux/WSL runtime nespúšťal; overený bol Windows wrapper.
Produkčný deployment, záťaž a doménové/platobné toky sú mimo etapy 1 a neboli overované.

## Stav po dokončení

Samostatný JAR bol zastavený. Vlastný Compose kontajner a sieť boli odstránené cez `down`,
volume `taxido10-local-postgres-data` s lokálnou V1 bol zachovaný. Testcontainers svoje kontajnery
ukončil. Docker Desktop ani kontajnery iných projektov sa nevypínali.

Pôvodný TAXIDO zostal bez zápisov. React, Kotlin a existujúce architektonické dokumenty sa nemenili.
Nevykonal sa Git commit. Odporúčaný ďalší krok je samostatná etapa Identity a oprávnení po potvrdení
session/OIDC variantu a matice práv; tento bootstrap do nej automaticky nepokračuje.
