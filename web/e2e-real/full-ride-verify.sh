#!/bin/sh
# Run inside the existing disposable Linux Maven runner with an anonymous target volume.
set -u
test -d /host-results || exit 1
case "${1:-}" in
  focused) name=focused; sh mvnw -B -ntp -Dtest=CustomerDispatchDriverHttpLifecycleIntegrationTest test > /host-results/i19-focused.log 2>&1 ;;
  verify) name=verify; sh mvnw -B -ntp verify > /host-results/i19-verify.log 2>&1 ;;
  *) exit 2 ;;
esac
result=$?
mkdir -p "/host-results/i19-$name-reports"
cp -R target/surefire-reports/. "/host-results/i19-$name-reports/"
exit "$result"
