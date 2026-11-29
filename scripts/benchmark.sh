#!/usr/bin/env bash
# Benchmark: renders the same image with 1, 2 and 3 workers, in dynamic mode then static mode,
# records the job time into benchmark/results.csv, then draws benchmark/speedup.png with gnuplot.
# Needs the cluster images built (docker compose build). Takes ~6 minutes with the defaults.
# Override the render with env vars, e.g.:  MAXITER=4000 ./scripts/benchmark.sh
set -euo pipefail
cd "$(dirname "$0")/.."

PRESET="${PRESET:-burning-ship-detail}"   # uneven cost, and not symmetric top/bottom
WIDTH="${WIDTH:-6000}"
HEIGHT="${HEIGHT:-6000}"
MAXITER="${MAXITER:-8000}"
CSV=benchmark/results.csv

mkdir -p benchmark
docker compose up -d rsyslog worker1 worker2 worker3 > /dev/null 2>&1

# Keep exactly the first $1 workers running.
use_workers() {
  for i in 1 2 3; do
    if (( i <= $1 )); then docker start "hydra-worker$i" > /dev/null; else docker stop "hydra-worker$i" > /dev/null; fi
  done
}

# Runs one render and prints the job time in seconds (as measured by the master).
run_once() {   # $1 = mode, $2 = workers
  HYDRA_ARGS="--workers $2 --mode $1 --preset $PRESET --width $WIDTH --height $HEIGHT --maxIter $MAXITER" \
    docker compose up -d --force-recreate master > /dev/null 2>&1
  for _ in $(seq 1 900); do
    [[ "$(docker inspect -f '{{.State.Status}}' hydra-master)" == "exited" ]] && break
    sleep 1
  done
  if [[ "$(docker inspect -f '{{.State.ExitCode}}' hydra-master)" != "0" ]]; then
    echo "benchmark: master failed ($1 mode, $2 workers), see: docker logs hydra-master" >&2
    exit 1
  fi
  docker logs hydra-master 2>&1 | sed -nE 's/.*Job 1 finished: .* in ([0-9.]+) s.*/\1/p'
}

echo "Benchmark: $PRESET ${WIDTH}x${HEIGHT}, maxIter $MAXITER"
echo "mode,workers,seconds,speedup" > "$CSV"
baseline=""
for mode in dynamic static; do
  for n in 1 2 3; do
    use_workers "$n"
    sleep 3   # let the started workers come up
    secs=$(run_once "$mode" "$n")
    baseline="${baseline:-$secs}"   # dynamic with 1 worker is the reference
    speedup=$(awk -v b="$baseline" -v s="$secs" 'BEGIN { printf "%.2f", b / s }')
    echo "$mode,$n,$secs,$speedup" | tee -a "$CSV"
  done
done
use_workers 3

echo "Drawing benchmark/speedup.png ..."
docker compose run --rm --build plot > /dev/null
echo "Done: $CSV and benchmark/speedup.png"
