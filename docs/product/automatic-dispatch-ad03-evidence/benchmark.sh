#!/bin/sh
set -eu
test "${TAXIDO_AD03_BENCHMARK:-}" = yes
sh mvnw -B -ntp test-compile dependency:build-classpath -Dmdep.outputFile=target/ad03-benchmark-classpath.txt
exec java -Xmx512m -cp "target/test-classes:target/classes:$(cat target/ad03-benchmark-classpath.txt)" eu.taxido.backend.AutomaticDispatchLoadBenchmark
