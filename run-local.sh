#!/usr/bin/env bash
# Local run without Docker: 1 master + 3 workers as separate JVMs on this machine.
# Extra arguments go to the master, e.g.: ./run-local.sh --width 3000 --height 2000
set -euo pipefail
cd "$(dirname "$0")"

./build.sh

java -Djava.rmi.server.hostname=localhost -cp out hydragrid.master.MasterServer --workers 3 "$@" &
MASTER_PID=$!

for i in 1 2 3; do
  java -cp out hydragrid.worker.Worker --id "worker$i" --master localhost &
done

wait "$MASTER_PID"   # master exits when the image is written
wait || true         # workers exit on their own once the master is gone
echo "Done. Image is in output/"
