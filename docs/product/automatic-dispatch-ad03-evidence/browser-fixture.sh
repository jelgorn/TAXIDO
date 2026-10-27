#!/bin/sh
set -eu
test "${TAXIDO_AD03_BROWSER_FIXTURE:-}" = yes
sh mvnw -B -ntp test-compile dependency:build-classpath -Dmdep.outputFile=target/ad03-browser-classpath.txt
exec java -Xmx512m -cp "target/test-classes:target/classes:$(cat target/ad03-browser-classpath.txt)" eu.taxido.backend.AutomaticDispatchBrowserFixture
