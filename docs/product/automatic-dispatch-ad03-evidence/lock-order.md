# AD03 — lock graph a failure matrix pred migráciou

Audit základu `6fef970`: AD02 evaluate je NEVER, bez scheduleru/claimu; pair UNIQUE je booking/driver a ADMIN môže mať viac OFFERED. ASSIGNED/ACTIVE vytvára iba DRIVER accept. Limiter je per JVM.

## Graph

Business create: Fleet → sorted Accounts → Booking → Coordination → Driver → Vehicle → Location → Offer. Offer aj active_offer_id sa potvrdia v jednej transakcii. ADMIN takeover: Fleet → sorted Accounts → Booking → Coordination → Offers. Reconciliation ostáva Offer-only, bez spätného Coordination locku. ACCEPT má pôvodné business locky; readiness Booking bráni ďalšiemu create aj pred následným workflow recovery.

Claim inicializácia: Booking SKIP LOCKED → Coordination SKIP LOCKED; nezískava následne Fleet/Accounts. Inicializácia FK preto nikdy nedrží Coordination a nečaká na skorší Booking lock. Claim/finish/budget transakcie sú krátke, bez HTTP. Provider attempt budget: Coordination → singleton quota → quota slot; nikdy potom nežiada business lock. Quota nemá cestu späť do Coordination. Finish používa iba Coordination. Žiadny business command nedrží quota počas provider volania.

Koordinačné hodiny a lease sú PostgreSQL clock_timestamp, nie JVM čas. Owner UUID + monotonická generation + neexpirovaná lease sa overia po čakaní aj na konci create. Stale worker nemôže zmeniť ani active offer ani retry plán. DB je primárna koordinácia; lokálny semaphore iba obmedzuje počet threadov.

## Failure matrix

| Pád/zmena | Trvalý výsledok a recovery |
|---|---|
| Po claime/pred ETA | Lease expiruje, ďalší owner zvýši generation; starý owner je fenced |
| Po rezervácii provider budgetu | Konzervatívne spotrebovaný request/elements; bez refundu a bez restart bypassu |
| Po ETA/pred create | Bez offer; nový owner vyžaduje nové čerstvé ETA |
| Po offer insert/pred coordination update alebo commit | Jedna transakcia rollbackne oba zápisy |
| Po commite/pred odpoveďou | active_offer_id aj immutable offer existujú; recovery počká na pôvodný offer |
| DECLINE/EXPIRED/REVOKED | Najprv uzavretý fyzický offer pod lockmi, potom nový evaluation; pair sa nikdy neobnoví |
| ACCEPT/CANCEL/EXPIRE | Booking je autorita; žiadny ďalší create, workflow TERMINAL |
| ADMIN takeover počas ETA | Booking/Coordination serializácia zneplatní claim; manuálny režim sa sám neobnoví |
| Lock timeout/outage | Sanitizovaný outcome, bounded backoff/lease recovery; žiadny busy loop |

MANUAL takeover odmietne stále akčnú SYSTEM ponuku; neanuluje prijatú jazdu. ADMIN replay existujúceho páru nemení audit. Legacy booking s ľubovoľnou ponukou sa pri prvom zaradení ponechá manuálny. Null searchDeadline sa do automatického výberu nezaradí.
