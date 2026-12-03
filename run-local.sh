#!/usr/bin/env bash
# Local run without Docker: 1 master + 3 workers as separate JVMs on this machine.
# Extra arguments go to the master, e.g.: ./run-local.sh --preset julia-classic,tricorn
set -euo pipefail
cd "$(dirname "$0")"

./build.sh

# Each JVM needs its own status port on localhost: master 8081, workers 8082-8084.
java -Djava.rmi.server.hostname=localhost -cp out hydragrid.master.MasterServer --workers 3 --httpPort 8081 "$@" &
MASTER_PID=$!

WORKER_PIDS=()
for i in 1 2 3; do
  java -cp out hydragrid.worker.Worker --id "worker$i" --master localhost --httpPort $((8081 + i)) &
  WORKER_PIDS+=($!)
done

wait "$MASTER_PID"   # master exits when all jobs are done
# Workers would otherwise wait for a new master forever, so stop them.
kill "${WORKER_PIDS[@]}" 2>/dev/null || true
wait 2>/dev/null || true
echo "Done. Images are in output/"
