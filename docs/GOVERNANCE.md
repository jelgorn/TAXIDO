# Správa dokumentácie

- Jedna téma má jedného vlastníka: existujúci dokument z [indexu](README.md). Neduplikuj API, stavy ani počty testov.
- Dokument meň, len keď sa zmenila funkcionalita, architektúra, konfigurácia alebo prevádzkový postup.
- **Po tasku nevytváraj report, changed-files ani evidence Markdown.** Výsledok patrí do konverzácie a commitu;
  trvalé fakty do vlastníckeho dokumentu; nové blokery do [STATUS](STATUS.md).
- História zostáva v Gite. Neaktuálny dokument uprav alebo zmaž; nevytváraj archív.
- Screenshoty a výstupy runnerov sa neverzujú (`docs/**/*-evidence/` je ignorované).
- Trvalá zmena hranice, trust modelu alebo vlastníctva dát potrebuje ADR (problém, rozhodnutie, dôsledky,
  stav schválenia). Schválené ADR sa spätne neprepisuje, nahrádza sa nástupcom.
- Implementované, aktivované, otestované, živo overené a vydané sú rôzne stavy. Test dokazuje len svoj scenár.
  Vizuálne schválenie vyžaduje výslovný súhlas vlastníka.
- Existujúce Flyway migrácie sa neprepisujú. Do dokumentov, logov a artefaktov nepatria tajomstvá ani súkromné hodnoty.
