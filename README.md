# HydraGrid

> *Cut off a head, and the grid grows it back.*

HydraGrid is a small master/worker cluster that renders escape-time fractals (Mandelbrot, Julia,
Burning Ship, Tricorn, Multibrot) in parallel, with a Linux monitoring stack around it:
centralized rsyslog, cAdvisor + Prometheus + Grafana, an alert script and a log cleanup job.

Each worker is called a **head**. Stop one in the middle of a render (`docker stop hydra-worker2`).
The master notices the missing heartbeats, gives that worker's tiles to the other heads, and the
image still comes out complete. Start the worker again and it rejoins, even in the middle of a job.

It is a 2nd-year mini-project covering two courses: *Systèmes Répartis* (RMI, TCP sockets,
load balancing, failure detection) and *Administration Système Linux* (rsyslog, metrics,
alerting, cron cleanup). The Java side uses only the plain JDK (no Maven, no frameworks, no libraries).

---

## Architecture

```mermaid
flowchart LR
  subgraph compute["Render cluster"]
    M["hydra-master<br/>MasterServer<br/>RMI :1099 / :1100<br/>TCP :5000"]
    W1["hydra-worker1<br/>(Head 1)"]
    W2["hydra-worker2<br/>(Head 2)"]
    W3["hydra-worker3<br/>(Head 3)"]
  end
  W1 & W2 & W3 -- "RMI: registerWorker, heartbeat every 2 s, requestTask" --> M
  W1 & W2 & W3 -- "TCP: tile results (raw iteration counts)" --> M
  M -- "PNG (+ partial.png during the render)" --> OUT[("./output")]
  OUT --> V["hydra-viewer :8080<br/>live viewer"]

  M & W1 & W2 & W3 -- "syslog UDP 514" --> R["hydra-rsyslog"]
  R --> CL[("./central-logs/&lt;host&gt;.log")]

  CA["hydra-cadvisor"] -- "per-container CPU, RAM, net, disk I/O" --> P["hydra-prometheus :9090"]
  P --> G["hydra-grafana :3000<br/>HydraGrid: Cluster Overview"]

  A["hydra-alerts<br/>alert.sh every 15 s + cron"] -- "PromQL (curl + jq)" --> P
  A -- "alert lines" --> AL[("./alerts/alerts.log")]
  A -- "logger (syslog)" --> R
  A -- "cron: cleanup_logs.sh" --> CL
  CL -- "old logs, tar.gz" --> AR[("./archive")]
```

| Container | Role |
|---|---|
| `hydra-master` | Splits the image into tiles, hands them out over RMI, receives results over TCP, applies the color palette, writes PNGs. Runs the requested jobs one after another, then exits. |
| `hydra-worker1..3` | Pull a tile, compute raw iteration counts, upload them over TCP, repeat. Send a heartbeat every 2 s. When the master goes away they wait for the next master. |
| `hydra-rsyslog` | Central syslog server (UDP/TCP 514). Writes one file per host to `./central-logs/`. |
| `hydra-cadvisor` | Metrics agent: CPU, memory, network and disk I/O of every container. |
| `hydra-prometheus` | Scrapes cAdvisor every 5 s. UI at http://localhost:9090 |
| `hydra-grafana` | Auto-provisioned dashboard **HydraGrid: Cluster Overview** at http://localhost:3000 (no login needed). |
| `hydra-viewer` | nginx serving a live viewer at http://localhost:8080. It checks `output/partial.png` every second, swaps in each new version once fully loaded, and shows when the master last wrote it. |
| `hydra-alerts` | Runs `alerts/alert.sh` every 15 s, and `scripts/cleanup_logs.sh` from cron. |

### How a render works
1. **Registration (RMI):** each worker looks up `MasterService` in the RMI registry and calls `registerWorker(workerId, host)`.
2. **Tiles:** the master splits the image into tiles (default 100×100). A tile is described by a `Task` that holds everything needed to compute it (job id, rectangle, image size, center/zoom, maxIter, fractal name and parameters). So the same workers can serve any number of jobs without restarting.
3. **Load balancing (pull model):** a worker calls `requestTask`, computes the tile, uploads it, then asks for the next one. Fast workers simply ask more often. The `--mode static` flag instead pre-splits the tiles into one contiguous band per worker; it exists only so the benchmark can compare the two.
4. **Results (TCP):** one connection per tile. The header is 5 big-endian ints `jobId, tileId, width, height, length`, followed by `length` 16-bit iteration counts. Workers send **raw iteration counts, not colors**. The master applies the palette, so the same data could be recolored without recomputing.
5. **Failure detection:** a separate worker thread calls `heartbeat` every 2 s, even while a tile is being computed. Every second the master checks the heartbeats. A worker silent for more than 6 s is declared **DEAD**, and its unfinished tiles (in progress, or its static band) go back into the shared queue. A worker that restarts faster than that (e.g. `docker restart`) registers again under the same id; its previous process's tiles are lost, so they go back into the queue the same way. A result that arrives late or twice, or that belongs to an older job, is ignored, so every tile is painted exactly once.
6. **Output:** during the render the master saves `output/partial.png` about once a second (every 2–3 s for very large images, where PNG encoding itself takes ~2 s), then `output/<job>.png` at the end. Each file is written as `x.tmp.png` and then atomically renamed, so a reader such as the live viewer never sees a half-written PNG.

Docker + RMI: RMI stubs carry the master's address, so the master runs with
`-Djava.rmi.server.hostname=hydra-master`. It exports its remote object on a **fixed port (1100)**,
next to the registry on 1099.

---

## Requirements
- **Docker Desktop** (or Docker Engine + Compose v2). Everything runs in containers.
- Only for running without Docker: **JDK 17+** and a bash shell (Git Bash on Windows).
- No `.env` file, no API tokens, no external services.

## Quick start

```bash
docker compose up -d --build
```

The master renders three presets (`mandelbrot-full`, `julia-classic`, `burning-ship-detail`) into
`./output/` and exits. Everything else keeps running.

- Dashboard: http://localhost:3000 (opens directly on *HydraGrid: Cluster Overview*)
- Live render: http://localhost:8080 (the image assembling tile by tile)
- Logs: `./central-logs/hydra-master.log`, `hydra-worker1.log`, …
- Alerts: `./alerts/alerts.log`

### Render something else
The master's arguments come from the shell variable `HYDRA_ARGS`:

```bash
# bash / Git Bash / Linux
HYDRA_ARGS="--preset seahorse-valley,tricorn,multibrot3" docker compose up -d master
```
```powershell
# PowerShell (the variable stays set for the session; clear it with: Remove-Item Env:HYDRA_ARGS)
$env:HYDRA_ARGS="--preset seahorse-valley,tricorn,multibrot3"; docker compose up -d master
```

Follow the master with `docker logs -f hydra-master`.

### Watch a render live
The default renders finish in a few seconds. For one you can actually watch (about 2 minutes),
open http://localhost:8080 and start a large run:

```bash
HYDRA_ARGS="--preset mandelbrot-full,julia-classic,burning-ship-detail --width 6000 --height 6000 --maxIter 8000" docker compose up -d --force-recreate master
```
```powershell
$env:HYDRA_ARGS="--preset mandelbrot-full,julia-classic,burning-ship-detail --width 6000 --height 6000 --maxIter 8000"; docker compose up -d --force-recreate master
```

Each image fills in from top to bottom, and the next one starts from black. The *updated* time
is when the master last wrote `partial.png`, so it stops moving once the run is over.
Open Grafana (http://localhost:3000) next to it to see the heads' CPU at the same time.

### Presets (`presets.properties`)
| Preset | Fractal | Palette |
|---|---|---|
| `mandelbrot-full` | Mandelbrot, whole set | fire |
| `seahorse-valley` | Mandelbrot, seahorse valley (zoom 120) | ocean |
| `elephant-valley` | Mandelbrot, elephant valley (zoom 150) | rainbow |
| `julia-classic` | Julia, c = −0.8 + 0.156i | fire |
| `julia-dust` | Julia, c = 0.285 + 0.01i | ocean |
| `burning-ship-detail` | Burning Ship, the "ship" | fire |
| `tricorn` | Tricorn (Mandelbar) | rainbow |
| `multibrot3` | Multibrot, degree 3 | grayscale |

### Options
Precedence: built-in defaults < preset < command line. So `--preset X --width 6000` works.

| Option | Default | Meaning |
|---|---|---|
| `--preset a,b,c` | none | Jobs to run one after another on the same workers |
| `--width`, `--height` | 1600, 1200 | Image size in pixels |
| `--tileSize` | 100 | Tile edge in pixels |
| `--maxIter` | 1000 | Iteration limit (max 32767, results travel as 16-bit shorts) |
| `--fractal` | mandelbrot | `mandelbrot`, `julia`, `burning-ship`, `tricorn`, `multibrot` |
| `--juliaC` | -0.8,0.156 | Julia constant `re,im` |
| `--multibrotDegree` | 3 | Exponent d in z^d + c |
| `--centerX`, `--centerY`, `--zoom` | -0.75, 0, 1 | Region; at zoom 1 the shorter side spans 3 units |
| `--palette` | fire | `grayscale`, `fire`, `ocean`, `rainbow` |
| `--mode` | dynamic | `dynamic` (pull) or `static` (pre-split, for benchmarking) |
| `--workers` | 1 (3 in compose) | Wait for this many workers before starting (max 60 s, then exit code 1) |
| `--presets`, `--out` | presets.properties, output | Preset file and output folder |
| `--httpPort` | 8081 | Port of the read-only `/status` and `/metrics` endpoint (master and workers); `0` = any free port, `off` = none |
| `--data` | none | Data folder holding `node.id`; a folder that belongs to another node id is refused (master and workers) |

### Run without Docker
```bash
./run-local.sh --preset julia-classic,tricorn
```
This compiles with `build.sh` (plain `javac --release 17`), then starts the master and 3 worker
JVMs on localhost. Each worker prints its PID at startup, so you can kill one
(`kill <pid>`, or `Stop-Process -Id <pid> -Force` in PowerShell) to watch the reassignment.
Status endpoints: master http://localhost:8081/status, workers on 8082, 8083 and 8084.

---

## Monitoring, alerts and log management

**Central logs.** [`SyslogLogger`](src/hydragrid/SyslogLogger.java) sends every log line as an
RFC3164 message over UDP (`<PRI>Nov 29 09:11:37 hydra-master hydragrid: [master] …`). Registration,
task assigned, task done, heartbeat lost, worker dead, task reassigned and job finished with its
duration are all logged; failures use severity *warning*. rsyslog writes one file per host:
`central-logs/hydra-master.log`, `hydra-worker1.log`, …, `hydra-alerts.log`.

**Dashboard.** Grafana is provisioned from
[`monitoring/grafana/provisioning/`](monitoring/grafana/provisioning/): a datasource and the
dashboard JSON. No clicking is needed. The top row shows *Heads alive*, whether the master is
*RENDERING*, total CPU of the heads, and Docker disk usage. Then come one panel per worker,
**Head 1 / Head 2 / Head 3** (CPU, with the 90% alert threshold drawn in red), and CPU, memory,
network and disk I/O per container.

**Node status and metrics.** The master and every worker serve a small read-only HTTP endpoint on
port 8081 inside the Docker network ([`StatusServer`](src/hydragrid/node/StatusServer.java), JDK
built-in HTTP server): `/status` (JSON: role, job progress, live workers, counters) and `/metrics`
(Prometheus text). Prometheus scrapes them as job `hydragrid`: tiles assigned, results accepted /
ignored / dropped, tiles reassigned, workers declared dead, tiles computed per worker. The master's
target shows *down* between runs because its container exits after its jobs. Try it:
`docker exec hydra-worker1 curl -s localhost:8081/status`, or query `hydragrid_worker_tiles_computed_total`
at http://localhost:9090.

**Alerts.** [`alerts/alert.sh`](alerts/alert.sh) queries the Prometheus HTTP API every 15 s and raises:
- `HIGH_CPU` (warning) when a worker's CPU is above `CPU_THRESHOLD` (default 90, where 100% means one full core);
- `WORKER_DOWN` (crit) when a worker container has not been seen by cAdvisor for 15 s.

Each alert is printed, appended to `alerts/alerts.log` and sent to rsyslog with `logger`, so it
also appears in `central-logs/hydra-alerts.log`. At most one alert per type and container every
2 minutes. All delivery happens in the single function `send_alert()`, so a Telegram or e-mail
channel could be added there. A busy worker sits at ~100% of a core, so heavy renders raise
`HIGH_CPU` by design.

**Log cleanup.** [`scripts/cleanup_logs.sh [DAYS]`](scripts/cleanup_logs.sh) (default 1) finds the
`*.log` files in `central-logs/` not modified for more than DAYS days. It packs them into
`archive/central-logs-<UTC timestamp>.tar.gz`, checks that the archive is readable, then deletes the
originals. A second run finds nothing to do. cron in `hydra-alerts` runs it every 10 minutes for the
demo ([`docker/alerts/crontab`](docker/alerts/crontab)). On a real server it would run nightly:
```
0 3 * * * LOG_DIR=/srv/hydragrid/central-logs ARCHIVE_DIR=/srv/hydragrid/archive /srv/hydragrid/scripts/cleanup_logs.sh 1
```
Run it by hand: `docker exec hydra-alerts sh -c "LOG_DIR=/central-logs ARCHIVE_DIR=/archive bash /scripts/cleanup_logs.sh 1"`.
rsyslog closes a host's file after about 1 idle minute, so the script never deletes a file rsyslog is still writing.

---

## Benchmark: dynamic vs static load balancing

```bash
./scripts/benchmark.sh
```
The script renders the same image with 1, 2 and 3 workers, in dynamic mode and then in static
mode. It writes the job times to [`benchmark/results.csv`](benchmark/results.csv) and draws
[`benchmark/speedup.png`](benchmark/speedup.png) with gnuplot (inside a small container, so nothing
needs to be installed). Default render: `burning-ship-detail`, 6000×6000, maxIter 8000 (about 6
minutes in total). Override it with `WIDTH`, `HEIGHT`, `MAXITER` or `PRESET`.

Measured on a 20-core laptop (Docker Desktop, WSL2), one run per point:

| Workers | Dynamic (pull) | Speedup | Static (pre-split) | Speedup |
|---|---|---|---|---|
| 1 | 50.5 s | 1.00 | 47.7 s | 1.06 |
| 2 | 29.9 s | 1.68 | 44.7 s | 1.13 |
| 3 | 17.2 s | 2.93 | 26.7 s | 1.89 |

![Speedup chart](benchmark/speedup.png)

**Why static loses:** escape-time fractals have very uneven cost. Points inside the set run all
8000 iterations, while points far outside escape after a few. With static bands, the 2-worker
split gives one worker the bottom half of the image, which contains almost the whole "ship", so the
other worker finishes early and then waits. With the dynamic pull model, a worker that finishes
just asks for another tile, so all workers stay busy until the end. With 1 worker both modes do
the same work; their ~5% difference shows the run-to-run noise.

---

## Tests

```bash
./test.sh              # build, then every test class (about 1 minute)
./test.sh Golden Job   # only the classes whose name contains one of these words
```
Plain JDK only: a small runner in [`test/hydragrid/test/`](test/hydragrid/test/) replaces JUnit.
Each test class runs in its own JVM, and a hanging test fails after its timeout.

| Test class | What it proves |
|---|---|
| `GoldenTest` | The 5 fractals, 4 palettes and 8 presets still produce exactly the v1 output (checksums recorded from commit `ad992cb`) |
| `JobTest` | Dynamic and static scheduling, reassignment of a dead worker's tiles, duplicate / malformed results rejected, invalid settings refused; the assembled image equals the reference |
| `MasterServerTest` | A worker that restarts within the heartbeat timeout gets its lost tile requeued |
| `DistributedRenderTest` | Real master + 3 worker JVMs over RMI and TCP: all 8 presets (dynamic) and 2 presets (static) are **pixel-identical** to a single-process render |
| `FailureRecoveryTest` | Real processes: a killed worker is declared dead and the image is still identical; a worker restarted after ~1 s does not hang the job |
| `NetTest` | An RMI call with no reply fails after the response timeout; a connect to a dead address fails within 3 s |
| `ResultReceiverTest` | Stalled tile uploads are dropped after the read timeout and cannot block other uploads |
| `NodeIdentityTest`, `StatusServerTest` | Node id file and its checks; `/status` and `/metrics` answers and errors |

The integration tests use localhost ports 1099, 1100 and 5000, so stop `run-local.sh` first.
The Docker cluster does not publish those ports, so it can keep running.

**Check any image against the reference** (single-process render, no tiles, no network):
```bash
java -cp out hydragrid.tools.VerifyImage --png output/julia-classic.png --preset julia-classic
# options of the render must match, e.g. --width 6000 --height 6000 --maxIter 8000
```
Expect `IDENTICAL: … matches the single-process reference`; otherwise it prints how many pixels
differ and exits with code 1.

---

## Course requirements → where they are

### Systèmes Répartis
| Requirement | Where |
|---|---|
| Workers register dynamically via **Java RMI** | [`MasterService`](src/hydragrid/MasterService.java) (`registerWorker`, `heartbeat`, `requestTask`), exported in `MasterServer.start()`; called from `Worker.work()` |
| Large data over **TCP sockets** | `Worker.sendResult()` → [`ResultReceiver`](src/hydragrid/master/ResultReceiver.java) (DataOutput/DataInputStream, header + raw shorts) |
| **Load balancing** algorithm | Dynamic pull: `MasterServer.requestTask()` → `Job.next()`. Static bands for comparison: `--mode static` in the [`Job`](src/hydragrid/master/Job.java) constructor. Measured by `scripts/benchmark.sh` |
| **Failure detection by heartbeat** | `Worker.startHeartbeats()` (every 2 s), `MasterServer.checkHeartbeats()` (DEAD after 6 s) |
| **Reassignment** of a dead worker's tiles | `Job.reassignFrom()` (from `MasterServer.markDead()`, and from `registerWorker()` when a worker restarts quickly); late or duplicate results ignored in `Job.accept()` / `MasterServer.onResult()` |
| Several jobs on the same running cluster | `--preset a,b,c`, [`JobConfig`](src/hydragrid/master/JobConfig.java), job id checked on every result |

### Administration Système Linux
| Requirement | Where |
|---|---|
| **Rsyslog**: logs of all machines centralized | [`SyslogLogger`](src/hydragrid/SyslogLogger.java) (UDP, RFC3164), `logger` in the scripts, [`docker/rsyslog/rsyslog.conf`](docker/rsyslog/rsyslog.conf) → `central-logs/<host>.log` |
| **Metrics agent + dashboard** (CPU, RAM, disk, I/O, network) | cAdvisor + [`prometheus.yml`](monitoring/prometheus/prometheus.yml) + provisioned Grafana [`hydragrid.json`](monitoring/grafana/provisioning/dashboards/hydragrid.json) |
| **Alert script** (threshold exceeded, worker down) | [`alerts/alert.sh`](alerts/alert.sh), run by the `hydra-alerts` container ([`docker/alerts/`](docker/alerts/)) |
| **Cleanup script** (archive + delete old logs, cron) | [`scripts/cleanup_logs.sh`](scripts/cleanup_logs.sh), cron in [`docker/alerts/crontab`](docker/alerts/crontab) |

---

## Project layout
```
src/hydragrid/            Task (tile descriptor), MasterService (RMI interface), SyslogLogger, Args, Net (timeouts)
  master/                 MasterServer, Job, JobConfig, ResultReceiver, Palette
  worker/                 Worker
  fractal/                Fractal, Fractals, Mandelbrot, Julia, BurningShip, Tricorn, Multibrot
  node/                   StatusServer (/status, /metrics), Json, NodeIdentity
  tools/                  VerifyImage (compare a PNG with the single-process reference)
test/                     Tests (plain JDK runner in test/hydragrid/test/)
build.sh, test.sh         Plain javac build (warnings are errors); build + run all tests
run-local.sh              Local run without Docker
presets.properties        Named render presets
docker-compose.yml        The whole cluster (hydra-* containers)
docker/                   Dockerfiles: java (master+workers), rsyslog, alerts, plot
monitoring/               Prometheus config, Grafana provisioning (datasource + dashboard)
viewer/                   Live viewer: index.html + nginx.conf (served by hydra-viewer)
alerts/alert.sh           Alert loop        scripts/   cleanup_logs.sh, benchmark.sh, plot_speedup.gp
output/  central-logs/  archive/  benchmark/   Generated at runtime
docs/                     HydraGrid 2.0 plan (HYDRAGRID2_PHASE0.md)
```

## Troubleshooting
- **`Only 2 of 3 workers registered within 60 s`**: the master waits for `--workers` heads (3 in compose), then exits with code 1. Start the missing worker, or lower `--workers` in `HYDRA_ARGS`.
- **Grafana shows no containers**: Docker 29 stores images through containerd by default, which older cAdvisor versions cannot read (`failed to identify the read-write layer ID` in `docker logs hydra-cadvisor`). This project uses cAdvisor **0.57.0**, which can.
- **Git Bash rewrites container paths** in `docker exec … /central-logs`: prefix the command with `MSYS_NO_PATHCONV=1`, or use PowerShell.
- **Times are in UTC** inside containers and in `central-logs/`. The viewer's *updated* time is in your browser's local time.
- **A port is already in use** (3000, 8080 or 9090): change the left number of that `ports:` entry in `docker-compose.yml`, e.g. `"8081:80"` for the viewer.
- **The viewer says "waiting for output/partial.png"**: no render has run yet since `output/` was emptied. Start one (see *Watch a render live*).
- **Local run on Windows**: allow Java through the firewall if asked (ports 1099, 1100, 5000).
- **`test.sh` fails with `Port already in use` / `BindException`**: a local master (`run-local.sh`) or an earlier test run is still holding port 1099, 1100 or 5000. Stop it and rerun.

## Possible extras
Ideas kept out of this version on purpose:
- Newton fractal (z³ − 1), which needs a root index next to the iteration count.
- A job submission form next to the live viewer.
- Viewer: ask nginx for `partial.png` only when it changed (`If-Modified-Since`), instead of downloading it every second.
- A notification channel (Telegram, e-mail) in `send_alert()`, plus "RESOLVED" messages when a worker comes back.
- Alertmanager instead of the bash loop; per-day log files with logrotate.
- Saving the raw iteration arrays so an image can be recolored offline with another palette.
- Work stealing or adaptive tile sizes.
- Several masters with leader election: planned as HydraGrid 2.0, see [`docs/HYDRAGRID2_PHASE0.md`](docs/HYDRAGRID2_PHASE0.md).
