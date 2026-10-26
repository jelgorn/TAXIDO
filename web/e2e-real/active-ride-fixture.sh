#!/bin/sh
# Run only inside the documented disposable Linux runner, after the full Maven verification.
set -eu
test "${TAXIDO_I18_BROWSER_FIXTURE:-}" = yes
test -d /host-results
sh mvnw -B -ntp test-compile dependency:build-classpath -Dmdep.outputFile=target/i18-browser-classpath.txt
java -cp "target/test-classes:target/classes:$(cat target/i18-browser-classpath.txt)" eu.taxido.backend.DriverActiveRideBrowserFixture
