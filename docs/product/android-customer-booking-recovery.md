# I25-A — durable booking create recovery

`BookingCommands` je jeden Application-owned command owner. Activity-owned BookingViewModel iba zbiera stav
a odovzdáva vedomé akcie. Mutex používa tryLock, takže druhý submit sa nezačne neskôr zo skrytej fronty.

## Záznam a retencia

Pred prvým POST sa atómovo uloží AES256-GCM ciphertext do app-private noBackupFilesDir/booking-intents.v1.
Alias `taxido.customer.booking.v1` a AAD `TAXIDO/customer-booking/v1/<accountId>` sú oddelené od refresh store.
Súbor je pomenovaný SHA-256 accountId; každý účet má vlastný ciphertext. Čerstvý96-bit IV a AtomicFile/fsync
kopírujú existujúci Keystore vzor, bez zmeny refresh kľúča/formátu.

Presné schema1: accountId, quoteId, CASH, pôvodný key, createdAt, voliteľný bookingId, PENDING/RECEIVED.
Žiadny contact, GPS, route/quote JSON, access/refresh token, SavedState, Room ani plaintext SharedPreferences.
Po prijatí receipt sa bookingId uloží pred GET detail. Receipt201 môže byť historický SEARCHING; zobrazenie používa čerstvý GET.

Unresolved intent nemá automatický časový expiry alebo logout cleanup. Odstráni sa až po jednoznačnom aktuálne autorizovanom
GET detail pre vlastný quote/booking, alebo po jednoznačnom odmietnutí prvého pokusu bez skoršej neistoty.
Chyba pri neskoršom replay nevymaže dôkaz možného skoršieho commitu. B nevidí/neprehrá intent A; A ho po návrate nájde.

## Neistý výsledok

Bootstrap/RESUME vykonávajú iba bezpečné GET. Pri neznámom bookingId sa prechádzajú ACTIVE aj HISTORY,
opaque cursory, najviac10 strán na scope. Neúplný alebo prázdny výsledok **nedokazuje absenciu**.
Iba jeden kandidát rovnakého quoteId a následný overený detail vyrieši intent. Opakujúci sa cursor, malformed body,
network/503/404 alebo zmena epoch ponechá UNKNOWN; žiadny nový key ani implicitný POST.
ViewModel má bounded60s foreground operáciu a zahodí oneskorené výsledky inej epoch.

Používateľ môže výslovne potvrdiť „Overiť pôvodnú objednávku opätovným odoslaním“ v dialógu.
Aj vtedy sa najprv skúsi GET; pri nevyriešení sa odošle identické CASH telo s pôvodným key.
Ak GET už booking nájde, ďalší POST sa nevykoná. Po idempotentnom201 vždy nasleduje detail GET.

## Poškodenie / strata kľúča

Ciphertext sa pri chybe nemaže a stav sa nevydáva za „žiadna objednávka“. Nové create/replay je blokované,
UI ponúka overenie úložiska a vysvetlí potrebu kontroly serverových jázd/podpory. Ani vymazanie app dát neruší jazdu.
Bez overiteľného pôvodného intentu sa nesmie odhadovať key ani automaticky vytvoriť náhradná objednávka.
Fyzická strata Keystore/OEM/restore politika vyžaduje samostatný device gate; JVM overuje wrong-key/corruption a ponechanie dôkazu.

## Dôkaz

Reálny I25-A relay stratí až odpoveď úspešného Spring201, dočasne zneprístupní list GET, potom host zabije proces.
Nový Android proces načíta ten istý encrypted key, neposiela POST, izoluje druhý účet a čaká na explicitný replay.
SQL kontroluje jeden booking/receipt/create audit a nemenný quote snapshot. Tokeny/kľúče/PII sa nelogujú.
[Verzované výsledky](../design/cust03-evidence/README.md).
