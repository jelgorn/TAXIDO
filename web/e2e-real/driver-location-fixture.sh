#!/bin/sh
set -eu
test "${TAXIDO_AD01_BROWSER_FIXTURE:-}" = yes
test -d /host-results
sh mvnw -B -ntp test-compile dependency:build-classpath -Dmdep.outputFile=target/ad01-browser-classpath.txt
java -cp "target/test-classes:target/classes:$(cat target/ad01-browser-classpath.txt)" eu.taxido.backend.DriverLocationBrowserFixture
