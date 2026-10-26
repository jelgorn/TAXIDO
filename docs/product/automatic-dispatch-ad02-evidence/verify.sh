#!/bin/sh
# Disposable Maven runner; all output stays in ignored backend/target via /host-results.
set -u
test -d /host-results || exit 1
case "${1:-}" in
  focused) name=focused; sh mvnw -B -ntp -Dtest=GoogleRouteMatrixEtaTest,GeographicDriverDiscoveryIntegrationTest,AutomaticDispatchAd02IntegrationTest,AutomaticSystemOfferTest,AutomaticDispatchConfigurationTest,AutomaticDispatchRankingTest,EtaProviderGuardTest,PricingConfigurationTest,ModuleBoundaryTest test > /host-results/ad02-focused.log 2>&1 ;;
  verify) name=verify; sh mvnw -B -ntp verify > /host-results/ad02-verify.log 2>&1 ;;
  *) exit 2 ;;
esac
result=$?
mkdir -p "/host-results/ad02-$name-reports"
cp -R target/surefire-reports/. "/host-results/ad02-$name-reports/"
if test -f target/ad02-geo-benchmark.json; then cp target/ad02-geo-benchmark.json /host-results/; fi
exit "$result"
