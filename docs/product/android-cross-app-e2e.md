# I25-C — Customer Android ↔ Driver Android

Samostatný test `AndroidCrossAppFixture` rozširuje existujúci I22/D1 harness. Spúšťa disposable PostgreSQL17.11,
Mailpit1.32.0 a Spring s Flyway V1–V26, runtime taxido_app a skutočnými AD03 scheduler/worker vláknami.
Syntetické identity, customer profil, schválený vodič, vozidlo, fleet a tarifa vznikajú cez existujúce HTTP kontrakty.
SQL sa používa iba na čítanie invariantov. Neexistuje nový produkčný endpoint alebo migrácia.

Routes/Matrix/FCM providery sú lokálne adaptéry. Google Routes a Matrix formáty overuje existujúci backend;
ponuku vytvára reálny worker a durable push outbox. Lokálny FCM payload sa odovzdá existujúcemu Driver
push-test kontraktu a otvorí skutočný notification PendingIntent. Toto nie je live Google/FCM dôkaz.
MD02 používa natívny GPS provider API37 emulátora s explicitným súhlasom, foreground service a skutočným HTTP uploadom.

Dva samostatné APK/AVD odstraňujú súperenie UI o foreground. Produkčný FLAG_SECURE zostáva zapnutý.
Customer najprv cez C2 UI potvrdí pickup/VIA/dropoff, ECONOMY, serverový quote a CASH. Až potom sa Driver
prihlási, zaregistruje lokálne testovacie push zariadenie, prejde ONLINE a odošle čerstvú polohu. Customer potvrdí zobrazené SEARCHING, worker vytvorí
SYSTEM OFFERED a Driver výslovne prijme ponuku. Driver potom cez vlastné UI vykoná ARRIVE/START/COMPLETE.
Testovací koordinátor vždy čaká, kým Customer UI zobrazí predchádzajúci serverový status, pred ďalším krokom.
Neodosiela booking ani driver business príkazy za Android klientov.

Host ukončí Customer proces. Nový proces načíta dokončenú jazdu cez serverový HISTORY a DETAIL.
Druhý booking potom testuje skutočný CANCEL/ACCEPT súbeh: dva lokálne HTTP relays počkajú na oba nezávislé
Android POST requesty a súčasne ich pustia k backendu. Server rozhodne o jedinom víťazovi a Customer vykoná
GET reconciliation. Ak ACCEPT vyhrá, Driver po overení Customer UI dokončí aj druhú jazdu cez svoje UI.
Žiadna ponuka sa nevytvára cez ADMIN a AD03 evaluation sa nevolá manuálne.

Read-only audit overuje jeden create receipt na booking, jediný SYSTEM offer pre hlavnú jazdu,
ACCEPTED receipt, reservation, CREATE/ASSIGN/ARRIVE/START/COMPLETE audity, časovú postupnosť,
nemenný quote a RIDE_COMPLETED release. Po oboch scenároch nesmie zostať aktívna rezervácia.
Samostatné A/B gates pokrývajú committed create/cancel response loss, pôvodný idempotency replay,
account isolation, viac ACTIVE jázd a expiráciu quote bez POST.

Reprodukcia: po úspešných samostatných A/B gates vytvoriť dva dedikované API37 AVD,
zostaviť oba debug/test APK a test-only fixture, nastaviť TAXIDO_D1_TECH=yes a TAXIDO_I25_C_FIXTURE=yes,
spustiť AndroidCrossAppFixture. Potom z koreňa repozitára:

```powershell
python -B mobile/customer-android/scripts/run_cust03_cross_app.py --customer emulator-5578 --driver emulator-5580
```

Runner vyžaduje AVD taxido_cust02_api37 a taxido_cust03_driver_api37. Secrets prenáša stdin do no_backup,
nikdy runner argumentmi; používa iba loopback reverse porty18130/18131/18140/18141, nakoniec ich odstráni.
APK hashes, výsledky, privacy scan a SQL verdict patria do [I25 evidencie](../design/cust03-evidence/README.md).
Úspech určuje iba nový skutočný beh; samotná existencia harnessu neznamená PASS.

Produkčné signed APK, živé Google/Firebase/SMTP, fyzický TalkBack/OEM, vizuálny sign-off a I26 zostávajú
samostatné otvorené gates. KMP/iOS nevzniká. D2B/D2-LIVE zostáva BLOCKED.
