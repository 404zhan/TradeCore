#!/usr/bin/env bash
set -euo pipefail
./mvnw -B -ntp -Pbench clean compile dependency:build-classpath -Dmdep.outputFile=target/cp
cp="target/classes:$(cat target/cp)"
java -Xmx512m -cp "$cp" dev.tradecore.Replay > bench/replay.json
java -cp "$cp" org.openjdk.jmh.Main MatchingBench -bm thrpt -tu s -rf json -rff bench/throughput.json
java -cp "$cp" org.openjdk.jmh.Main MatchingBench -bm sample -tu us -rf json -rff bench/latency.json
