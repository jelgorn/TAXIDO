#!/bin/sh
set -eu
test "${TAXIDO_I19_BROWSER_FIXTURE:-}" = yes
test -d /host-results
sh mvnw -B -ntp test-compile dependency:build-classpath -Dmdep.outputFile=target/i19-browser-classpath.txt
java -cp "target/test-classes:target/classes:$(cat target/i19-browser-classpath.txt)" eu.taxido.backend.FullRideBrowserFixture
