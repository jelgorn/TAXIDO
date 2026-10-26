#!/bin/sh
set -u
test -d /host-results || exit 1
case "${1:-}" in
  focused) name=focused; sh mvnw -B -ntp -Dtest=DriverLocationIntegrationTest,DriverLocationPolicyTest test > /host-results/ad01-focused.log 2>&1 ;;
  verify) name=verify; sh mvnw -B -ntp verify > /host-results/ad01-verify.log 2>&1 ;;
  *) exit 2 ;;
esac
result=$?
mkdir -p "/host-results/ad01-$name-reports"
cp -R target/surefire-reports/. "/host-results/ad01-$name-reports/"
exit "$result"
