# AD03 — fault injection a pokrytie

Autoritatívne finálne počty sú v [gate-results.json](gate-results.json). Žiadne test-only IPC, provider prepínač alebo pause hook nie sú súčasťou produkčného JAR ani HTTP API.

| Invariant / porucha | Konkrétny dôkaz |
|---|---|
| Dve concurrent claims, jediný owner/generation | AutomaticOrchestrationIntegrationTest.concurrentClaimsHaveOneOwnerAndGeneration |
| Dva skutočné Spring/JVM schedulery a jedna DB | AutomaticDispatchMultiJvmIntegrationTest.twoActualJvmSchedulersCreateOneOfferAndDeclineContinuesToOtherDriver; reálne browser fixture má tiež dve JVM |
| A OFFERED blokuje B; decline → B accept; jedna ACTIVE rezervácia | Sekvenčný integračný test a hlavný browser scenár; SYSTEM audit bez ADMIN create |
| Fyzický expired OFFERED sa uzavrie pred B | expiredPhysicalOfferIsClosedBeforeNextCreate + druhý browser scenár |
| Pád pred offer/workflow commitom | exceptionBeforeCommitRollsBackOfferAndCoordinationTogether: repository spy vyhodí výnimku po koordinovanom zápise; oba zápisy aj audit rollback |
| Lease vyprší až pred samotným commitom | leaseExpiringAfterInsertButBeforeCommitRollsBackBothRecords: 2,1s pause po poslednej aplikačnej kontrole; deferred DB constraint odmietne commit |
| Tvrdý pád JVM po committed offer | hardProcessCrashAfterOfferCommitRecoversOriginalActiveOffer: Runtime.halt(71), nový proces nájde presne pôvodný offerId a jediný creation audit |
| Starý proces po prevzatí lease | suspendedOldJvmCannotCommitAfterLeaseTakenByNewJvm: stará JVM pozastavená po ETA pred owning create, 2s DB lease vyprší, nová JVM s čerstvou GPS vytvorí ponuku, stará po uvoľnení nič nepridá |
| Zmena počas ETA bez DB business transakcie | Pôvodné AD02 changedGpsDuringProviderCallRejectsEveryOldDecision a provider transaction guard ostávajú nezmenené; aplikácia revaliduje aj claim pri create |
| Tvrdý pád po budget reservation | persistentRollingBudgetCannotBeBypassedBySecondJvmOrRestart: parent aj peer rezervujú jednotky, peer sa destroyForcibly, ďalšia JVM nemôže obnoviť limit; trvalý súčet elements=4 |
| Provider retry sa účtuje pred každým attempt | GoogleRouteMatrixEtaTest wire/retry/budget testy + povinný AttemptBudget callback v managed provider vetve; bez callbacku neexistuje implicitný default bypass |
| Pomalá DB budget reservation nesmie predĺžiť ETA deadline | slowPersistentReservationCannotExtendTheHttpRoundDeadline: rezervácia spotrebuje round, výsledok TIMEOUT a nula HTTP calls; providerRetryCannotBypassThePersistentAttemptReservation odmietne druhý request bez druhej povolenej rezervácie |
| Provider outage / circuit / quota | Tretí reálny browser scenár: stub 503, SEARCHING → Bookings EXPIRED bez offer/reservation; provider unit testy pokrývajú retry, circuit, rozpočty, timeouts a rezervu Pricingu |
| ADMIN počas pripravenej evaluation | adminTakeoverFencesPreparedWorkerAndAllowsMultipleManualOffers; aktívny SYSTEM offer vracia konflikt |
| Dvaja ADMIN a response replay | concurrentAdminTakeoversAreOneAuditedTransition: true/false receipts, jediný ADMIN transition audit |
| Vyčerpaný workflow a žiadny silent re-enable | exhaustedAutomaticWorkflowCanBeExplicitlyTakenOverButNeverReenabled; DB trigger odmieta MANUAL/TERMINAL → AUTO |
| Legacy manual / null deadline | legacyManualHistoryIsNeverAutomaticallyEnrolled; nullDeadlineIsNotDiscoveredAndDirectClaimFailsClosedWithoutProviderUse |
| CANCEL / ACCEPT / booking timeout | customerCancellationTerminatesWorkflowWithoutCapacity; sekvenčný accept a scheduler browser timeout. Owning Booking locks/readiness zastavia ďalšie create |
| Account/Driver/GPS/vehicle/Fleet/capacity zmeny a races | Nezmenené AD02 eligibility/race testy, AD01 location concurrency/security, ADMIN create/accept, BookingExpiration/DispatchReconciliation a celý Maven verify |
| Authorization / API / DB least privilege | takeoverRequiresRealAdminAndDoesNotExposeAWorkerTrigger kontroluje 403 aj absenciu mappingu; v25RuntimeGrantsAreColumnScopedAndAuditHasNoMutationPrivileges; pôvodný RuntimeLeastPrivilege a ModuleBoundaryTest |
| GPS owner / takeover UI scope | foreground-location.test.tsx, pôvodné location.test.tsx, takeover.test.tsx; reálny prechod dashboard → offers s výslovným súhlasom |

Testový stop pred create simuluje dlhú procesovú pauzu po návrate providera. Nepredstiera neobmedzené HTTP: produkčný provider má stále bounded timeout a round deadline. Waits sú bounded; nový proces v teste obnovuje vlastnú čerstvú GPS, aby pomalý štart JVM nezamenil odmietnutie stale GPS za fencing dôkaz.

Počiatočné testové iterácie odhalili duplicitné CLI properties vo fixture, normalizáciu veľkého písmena v syntetickom e-maile, nové legitímne active-vehicle čítanie na offers a limity/throttle pri benchmark generátore. Opravené sú fixture/očakávania podľa existujúcich kontraktov; neznižovali sa business/security assertions. Finálne gates sa vykonávajú bez skip flags.
