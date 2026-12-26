export const customerSteps = [
  [
    "customer-route",
    "Odkiaľ a kam?",
    "Vyber miesto nástupu a cieľ. Pred objednaním uvidíš vzdialenosť aj odhad ceny.",
  ],
  ["customer-vehicle", "Výber auta", "Porovnaj kategórie a ceny na svojej trase."],
  ["customer-order", "Objednávka", "Skontroluj miesta aj cenu a potvrď jazdu."],
  ["customer-driver", "Tvoj vodič", "Po pridelení vodiča si pozri jeho meno a údaje o aute."],
  ["customer-arrival", "Príchod auta", "Sleduj príchod vodiča a porovnaj evidenčné číslo pred nástupom."],
  ["customer-ride", "Počas jazdy", "Na mape sleduj, ako sa blížiš k cieľu."],
  ["customer-complete", "História jázd", "V histórii si znova otvor detail dokončenej cesty."],
] as const;
export const driverSteps = [
  [
    "driver-online",
    "Prejdi online",
    "Keď chceš prijímať ponuky, zapni režim online. Po práci sa prepni do režimu offline.",
  ],
  ["driver-offer", "Posúď ponuku", "Pozri si miesto nástupu a cieľ. Rozhodni sa, či jazdu prijmeš."],
  ["driver-pickup", "Vyzdvihni cestujúceho", "Po prijatí ponuky ťa navigácia nasmeruje k miestu nástupu."],
  ["driver-ride", "Vyraz do cieľa", "Po nástupe cestujúceho začni jazdu a sleduj navigáciu."],
  ["driver-complete", "Ukonči jazdu", "V cieli ukonči jazdu v aplikácii a skontroluj jej údaje."],
  ["driver-earnings", "Pozri si zárobky", "V prehľade si skontroluj sumy za dokončené jazdy."],
  ["driver-history", "Vráť sa k jazde", "V histórii nájdeš záznamy o svojich jazdách."],
] as const;
