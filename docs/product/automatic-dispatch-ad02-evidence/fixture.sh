#!/bin/sh
set -eu
test "${TAXIDO_AD02_EVIDENCE_FIXTURE:-}" = yes
test -d /host-results
sh mvnw -B -ntp test-compile dependency:build-classpath -Dmdep.outputFile=target/ad02-evidence-classpath.txt
java -cp "target/test-classes:target/classes:$(cat target/ad02-evidence-classpath.txt)" eu.taxido.backend.AutomaticDispatchEvidenceFixture
