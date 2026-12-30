# Running and reproducing TradeCore

## Standard setup

See the [Compose quick start](../README.md#run-locally). The Compose UI runs at http://localhost:8090. It binds to loopback. A generated .env password must remain consistent with the initialized volume. Commands below use a native PostgreSQL installation instead.

## Native Java 21 and PostgreSQL

The Maven wrapper fetches dependencies. Use Bash, PostgreSQL command-line tools and a local role with database creation and migration privileges. Supply a role you control and use new, dedicated database names. Tests create fixtures and temporarily alter a constraint. Never point tests at an important database.

```bash
export PGHOST=127.0.0.1 PGPORT=5432 PGUSER=tradecore
read -rs -p 'Local PostgreSQL password: ' PGPASSWORD
export PGPASSWORD
createdb tradecore_test
createdb tradecore
PGDATABASE=tradecore_test ./mvnw -B clean verify
PGDATABASE=tradecore java -Xmx512m -jar target/tradecore-1.0.0.jar
```

Open http://localhost:8080 or http://localhost:8080/swagger-ui.html. Flyway migrates on startup. Set SERVER_PORT to override the native port. The JaCoCo report is at target/site/jacoco/index.html. Stop with Ctrl+C. The browser stores its generated UUID locally.

## Reproduce the results

Use a separate checkout. The harness writes its output into bench/ and replaces previous measurements. Keep optional Kafka publishing off. Run the two experiments separately, with the server stopped before the JMH run.

### In-memory benchmark and synthetic replay

```bash
bench/engine.sh
```

This uses the Maven bench profile and runs a clean compile. It generates replay.json, throughput.json and latency.json under bench/. The optional profile compiles JMH benchmark sources separately from regular application builds. The synthetic replay uses a temporary file and no database.

### HTTP, WebSocket and PostgreSQL restart

Use Python 3.10+, Node 22+, curl, the PG environment variables above and a fresh database. For the 500-client probe, ensure both the client and server have a sufficient file descriptor limit, for example 2048. No other users should write to this database. Execute from the repository root.

```bash
set -e
./mvnw -B -ntp clean package -DskipTests
export PORT=18101 SERVER_PORT=18101 PGDATABASE=tradecore_bench
createdb "$PGDATABASE"
start_exchange() {
  java -Xmx512m -jar target/tradecore-1.0.0.jar >target/benchmark.log 2>&1 &
  exchange_pid=$!
  until curl -fsS "http://127.0.0.1:$PORT/actuator/health"; do
    kill -0 "$exchange_pid" || exit 1
    sleep 1
  done
}
stop_exchange() {
  kill -TERM "$exchange_pid"
  wait "$exchange_pid" || true
}
start_exchange
python3 bench/orders.py
node bench/fanout.mjs
python3 bench/restart.py before
stop_exchange
start_exchange
python3 bench/restart.py after
stop_exchange
```

The scripts use only standard Python and Node libraries. Run them in the indicated order so the recovery dataset matches the report. For an independent Kafka smoke test against a fresh disposable Compose instance, see [the workflow](../.github/workflows/verify.yml) and [test script](../bench/events.sh). The smoke test expects an empty NOVA book and topic and restarts the application container.
