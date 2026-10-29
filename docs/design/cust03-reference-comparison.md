# CUST-03 — originálne referencie a nové rendery

**VISUAL_REFERENCE_REVIEWED; VISUAL_APPROVAL_PENDING.**
[SHA-256 archívu a piatich entries](cust03-evidence/reference-provenance.json) boli znovu overené.
03M a 04C boli prečítané, pôvodná `04B2-C2-customer-search-light.png` otvorená.
PNG je hľadanie vodiča po objednávke; jeho „Simulovať priradenie vodiča“ nie je produkčná funkcia.
Pridelenie môže potvrdiť iba serverový Driver ACCEPT, nie lokálne tlačidlo alebo animácia.

I25-A confirmation uplatňuje 04C RideConfirmation: trasa, kategória, serverová cena, CASH a výslovný súhlas.
Neexistuje samostatný schválený Account/Booking confirmation dark/200% PNG; render vychádza z DS-01 tokenov.
I25-B stavový panel používa mapový kontext, neutrálne plochy a výrazný pravdivý status podľa search PNG.
Žiadna modelová cena, vozidlo, ETA alebo road polyline z referencií sa nekopíruje.

Nové snímky sú izolované androidTest renderovania so syntetickými údajmi, nie produkčný FLAG_SECURE bypass.
Obsah aj CTA rolujú pri 200%/landscape. [Screenshot matrix a technické výsledky](cust03-evidence/README.md).
Dizajnér musí osobitne schváliť confirmation/recovery, hustotu status panela, zoznamy a cancel dialóg.
Fyzický TalkBack/OEM, živé mapy/FCM/SMTP, release signing a produkčný readiness zostávajú oddelené gates.

B porovnanie: skontrolované searching/assigned pri384dp a dark/200% landscape. Produkčný default-off
mapový fallback sa nevydáva za živú mapu z demo referencie. Potvrdené booking súradnice nenahrádzame
vymyslenými adresami; vozidlo pochádza výhradne z assignment API. Hustota panela a zoznamy vyžadujú dizajnérsky sign-off.
