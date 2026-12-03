# HydraGrid 2.0: Phase 0 audit and architecture proposal

Status: **proposal; decisions D1–D4 settled (see §12); waiting for "go" on Phase 1.** No source file was changed for this phase.
Audited at commit `ad992cb` (`main`, in sync with `origin/main`, clean working tree).

Contents:
1. Repository inventory
2. Existing architecture
3. Master state inventory
4. Communication protocol inventory
5. Failure analysis and existing technical debt
6. Proposed HydraGrid 2.0 architecture
7. Proposed Java package structure
8. Proposed Docker topology
9. Implementation risks
10. Phase-by-phase plan
11. Feature-preservation checklist
12. Decisions needed before Phase 1

---

## 1. Repository inventory

| Area | Files | Notes |
|---|---|---|
| Java, shared | `Args`, `MasterService` (RMI interface + port constants), `SyslogLogger`, `Task` | 173 lines |
| Java, fractals | `fractal/Fractal`, `Fractals` (factory), `Mandelbrot`, `Julia`, `BurningShip`, `Tricorn`, `Multibrot` | 128 lines. Pure functions, no state. **Will not be touched.** |
| Java, master | `master/MasterServer`, `Job`, `JobConfig`, `Palette`, `ResultReceiver` | 557 lines |
| Java, worker | `worker/Worker` | 159 lines |
| Build | `build.sh` (`javac --release 17 -Xlint:all`), `run-local.sh` | No build tool, no dependencies |
| Config | `presets.properties` (8 presets) | Loaded by the master only |
| Docker | `docker-compose.yml`; `docker/java`, `docker/rsyslog`, `docker/alerts`, `docker/plot` Dockerfiles | 10 long-running containers + `plot` (tools profile) |
| Monitoring | `monitoring/prometheus/prometheus.yml` (scrapes cAdvisor only), Grafana provisioning + `hydragrid.json` | 12 panels |
| Ops scripts | `alerts/alert.sh`, `scripts/cleanup_logs.sh`, `scripts/benchmark.sh`, `scripts/plot_speedup.gp`, `docker/alerts/crontab`, `entrypoint.sh` | bash + curl + jq |
| Viewer | `viewer/index.html`, `viewer/nginx.conf` | nginx serves `./output/partial.png` |
| Docs | `README.md` (284 lines), `DEMO.md` (80 lines) | |
| Results | `benchmark/results.csv`, `speedup.png` | |
| **Tests** | **none in the repository** | The pixel-identity check (`Verify.java`) and the kill tests were run by hand from a scratch folder. They are **not reproducible from the repo today.** |

Java total: 1017 lines (about 820 of code). Git history: 3 commits (`Initial commit`, the full v1, `added a viewer`).

## 2. Existing architecture

```mermaid
flowchart LR
  subgraph cluster["one Docker network (default)"]
    M["hydra-master<br/>MasterServer<br/>RMI 1099/1100, TCP 5000"]
    W1["hydra-worker1"] & W2["hydra-worker2"] & W3["hydra-worker3"]
  end
  W1 & W2 & W3 -- "RMI registerWorker / heartbeat (2 s) / requestTask" --> M
  W1 & W2 & W3 -- "TCP 5000: one connection per tile" --> M
  M -- "partial.png ~1 s, <job>.png" --> OUT[("./output (bind mount)")]
  OUT --> V["hydra-viewer (nginx) :8080"]
  M & W1 & W2 & W3 -- "syslog UDP 514" --> R["hydra-rsyslog"] --> CL[("./central-logs")]
  CA["cAdvisor"] --> P["Prometheus :9090"] --> G["Grafana :3000"]
  A["hydra-alerts: alert.sh + crond"] --> P
  A --> R
```

### Important classes

| Class | Responsibility |
|---|---|
| `MasterServer` | RMI registry + exported object; worker table (`lastSeen`); heartbeat checker (1 s); runs jobs **sequentially, then exits**; saves `partial.png` every second; `main` parses CLI, waits for N workers (60 s max) |
| `Job` | Builds tiles from settings; dynamic queue / static per-worker bands; `next`, `reassignFrom`, `accept` (first copy wins); paints into a `BufferedImage` with the palette |
| `JobConfig` | defaults < preset < CLI; list of job specs |
| `ResultReceiver` | `ServerSocket` :5000 + 4 threads; reads header + shorts; calls `MasterServer.onResult` |
| `Palette` | iteration count → RGB (log shade, 4 palettes), applied on the master only |
| `Worker` | `lookup` (retry forever, 2 s) → `registerWorker` → loop `requestTask` / `compute` / `sendResult`; daemon heartbeat thread; RMI socket factory with 3 s **connect** timeout; DNS cache 5 s |
| `Task` | Serializable, self-contained tile descriptor; `re(px)` / `im(py)` pixel-center mapping |

### Current task lifecycle (as implemented)

```
Job created ─► tile in pending queue (or in a worker's static band)
requestTask ─► removed from queue, assignedTo[tile] = worker            (no id, no term, no lease)
worker computes ─► TCP upload ─► accept(): accepted.add(tile) ─► painted
worker silent > 6 s ─► markDead ─► reassignFrom: its static band + its unaccepted assigned tiles → pending
late/duplicate result ─► accepted.add fails ─► ignored; result for another jobId ─► ignored
```

### Current failure detection
- Worker → master: `heartbeat()` every 2 s from a daemon thread, plus every `requestTask` refreshes `lastSeen`.
- Master: every 1 s, any worker silent > 6 s is removed and its tiles requeued. A worker the master declared dead gets a `RemoteException` on its next call and re-registers.
- Master failure: **not detected by anything except the workers' RMI errors.** Workers loop on `lookup` until a new master appears. The job in progress is lost.

## 3. Master state inventory

| State | Where | Today | HydraGrid 2.0 treatment |
|---|---|---|---|
| Job list from CLI | `main` local variable | in memory | **Replicated**: one `JOB_CREATED` entry per job (queue of jobs) |
| Job id | loop counter `i + 1` | restarts at 1 for every master run | **Replicated**: job id = log index of its `JOB_CREATED` entry (unique forever) |
| Job settings | `Job` constructor input | in memory | **Replicated** in `JOB_CREATED` payload (the merged `Properties`, as text) |
| Tiles (`Task[]`) | `Job.tiles` | derived | **Derived** deterministically from settings on every replica |
| Completed tiles (`accepted`) | `Job` | in memory | **Replicated** (`TILE_COMPLETED`) |
| Tile pixel data (iteration counts) | painted into `BufferedImage`, raw data discarded | in memory | **Replicated**: compressed iteration counts inside `TILE_COMPLETED` |
| Image (`BufferedImage`) | `Job.image` | in memory | **Derived** on each replica from replicated iteration data + palette |
| `painted`, `tilesPerWorker` | `Job` | in memory | **Derived** from committed entries |
| Pending queue, static bands | `Job.pending`, `ownQueues` | in memory | **Leader soft state**, rebuilt from "not completed" on election |
| `assignedTo` | `Job` | in memory | **Leader soft state** + assignment id / term / lease (see decision D1) |
| Worker table `lastSeen` | `MasterServer` | in memory | **Leader soft state** (heartbeats are never replicated); registrations/failures are journaled as low-rate *events* |
| `startNanos` | `Job` | monotonic clock | **Replicated** wall-clock start in `JOB_STARTED` (observability only; see risk R9) |
| `job` (current) | `volatile` field | in memory | **Derived** from the replicated job table |
| Output PNG files | `./output` | files | **Derived artifacts**, written by the current leader from committed state |

## 4. Communication protocol inventory

| Port | Protocol | Server | Clients | Content |
|---|---|---|---|---|
| 1099/tcp | RMI registry | master | workers | lookup `MasterService` |
| 1100/tcp | RMI (JRMP) | master | workers | `registerWorker`, `heartbeat`, `requestTask` (+ RMI DGC traffic) |
| 5000/tcp | custom binary | master | workers | 5 big-endian ints `jobId, tileId, w, h, len` + `len` shorts. No reply. |
| 514/udp+tcp | syslog RFC3164 | rsyslog | all Java nodes (UDP), alerts (`logger`) | log lines, facility local0 |
| 8080 (internal) | HTTP | cAdvisor | Prometheus | metrics |
| 9090 (published) | HTTP | Prometheus | Grafana, alert.sh, user | PromQL |
| 3000 (published) | HTTP | Grafana | user | dashboard |
| 8080 → 80 (published) | HTTP | nginx viewer | browser | `index.html`, `output/*.png` |

Workers export no remote object and open no server socket.

### Assumptions that depend on a single master address
1. `Worker --master hydra-master` (one host, used for both RMI and TCP 5000).
2. `-Djava.rmi.server.hostname=hydra-master` in `docker-compose.yml`.
3. `run-local.sh` (`--master localhost`, waits for the master PID).
4. `scripts/benchmark.sh`: `docker compose up master`, waits for `hydra-master` to **exit**, parses `docker logs hydra-master` for `Job 1 finished`.
5. Grafana "Master" panel: `container_last_seen{name="hydra-master"}`.
6. `viewer`: reads `./output` written by the single master.
7. `DEMO.md` and `README.md` commands (`docker logs hydra-master`, `HYDRA_ARGS`, `docker compose up -d master`).
8. `alert.sh` `WORKERS` list (workers only; there is no master alert today).

## 5. Failure analysis and existing technical debt

| Failure | Behaviour today | Verdict |
|---|---|---|
| Worker process/container stops | detected in 6–7 s, tiles requeued, job completes | ✅ verified in v1 |
| Worker restarts **after** being declared dead | re-registers, receives tiles mid-job | ✅ verified |
| Worker restarts **within 6 s** (e.g. `docker restart`, fast crash loop) | `registerWorker` sees a known id and does **not** requeue its in-flight tile; the tile is never reassigned → **job can hang forever** | ⚠️ **latent bug, found by reading the code, not yet reproduced.** Phase 1 adds a test for it |
| Master process stops | the job in progress is lost; workers wait forever; someone must rerun the master; job restarts from tile 0 | ❌ single point of failure |
| Master restarts | job ids restart at 1, so an upload in flight from the old run can be accepted into the new job 1 if tile sizes match | ⚠️ low probability, wrong pixels possible |
| Network partition (packets dropped, not refused) | RMI calls have a **connect** timeout but **no read timeout**; a heartbeat or `requestTask` can block for minutes (TCP retransmission). TCP 5000 has no read timeout on the master either | ⚠️ must be fixed before partition tests (`sun.rmi.transport.tcp.responseTimeout`, socket `SO_TIMEOUT`) |
| Any host sends a forged/garbage result to :5000 | only size checks; the sender is not checked against the assignee | ⚠️ acceptable on a private network, will be fixed by assignment validation |
| Two workers started with the same `--id` | they silently share one identity | ⚠️ minor |
| rsyslog down | UDP lines lost, an error on stderr per line | accepted (UDP syslog) |
| Prometheus down | alert.sh prints an error and retries | ✅ |
| Docker host down | everything stops | out of scope; **this stays true in 2.0** |

Other debt:
- No automated tests in the repo (see §1). This is the first thing to fix: we cannot safely refactor the scheduler without a reproducible pixel-identity test.
- The cluster is **batch-shaped**: the master runs a fixed job list and exits. HA needs a long-running cluster with job submission.
- `ResultReceiver` sends no reply, so a worker cannot tell an accepted result from a dropped one.
- Partial PNG saving re-encodes the whole image every second (2–3 s for 6000×6000), on the scheduling node.

### Risk of modifying each subsystem

| Subsystem | Risk | Why |
|---|---|---|
| `fractal/*`, `Palette`, `Task.re/im` | **Do not modify** | pixel identity depends on them |
| `Job` scheduling | High | heart of the reassignment logic; needs tests first |
| `MasterServer` | High | becomes the leader-side "scheduler service"; most changes land here |
| `ResultReceiver` / TCP protocol | Medium | header must carry assignment id + term (protocol v2) |
| `Worker` | Medium | leader discovery; otherwise the compute loop stays the same |
| Compose / scripts / Grafana / alert.sh | Medium | many hard-coded `hydra-master` references (§4) |
| rsyslog, cleanup, cron | Low | unaffected, only new hostnames appear |

---

## 6. Proposed HydraGrid 2.0 architecture

### 6.1 Overview

```mermaid
flowchart LR
  subgraph voters["Raft voting membership (3 voters, majority = 2)"]
    A["hydra-master-a<br/>node-a<br/>voter, no compute"]
    B["hydra-master-b<br/>node-b<br/>voter, no compute"]
    W1["hydra-worker1<br/>worker1<br/>voter + compute"]
  end
  W2["hydra-worker2<br/>compute only"]
  W3["hydra-worker3<br/>compute only"]
  A <-- "Raft TCP :7000" --> B
  A <-- "Raft TCP :7000" --> W1
  B <-- "Raft TCP :7000" --> W1
  W1 & W2 & W3 -- "RMI :1099/:1100 to the LEADER" --> A
  W1 & W2 & W3 -- "TCP :5000 tile results to the LEADER" --> A
  D["hydra-dashboard :8080<br/>Java HttpServer + SSE"] -- "HTTP :8081 status/events/image" --> A & B & W1
  D -- "PromQL" --> P["Prometheus"]
  P -- "scrape /metrics :8081" --> A & B & W1 & W2 & W3
  P -- "scrape" --> CA["cAdvisor"]
```

(Arrows to `A` mean "to whichever node is the current leader".)

Every Java process is the same program, `hydragrid.node.NodeMain`, started with a node id and a role
configuration from `cluster.properties`:

| Node | Voter | Master-eligible | Computes | Persistent volume |
|---|---|---|---|---|
| `node-a` (`hydra-master-a`) | yes | yes | no | `node-a-data` |
| `node-b` (`hydra-master-b`) | yes | yes | no | `node-b-data` |
| `worker1` (`hydra-worker1`) | yes | yes | yes (stops computing while it is leader) | `worker1-data` |
| `worker2`, `worker3` | no | no (for now) | yes | none needed |

This is the **hybrid promotion** requirement: `worker1` is a compute worker that is also a full voter, so
it holds the committed log and can win an election. Workers 2 and 3 can be made eligible later through a
membership change (they would first join as non-voting *learners* and catch up, see 6.3).

Roles: `FOLLOWER`, `CANDIDATE`, `LEADER` are Raft roles. `COMPUTE_WORKER` is a capability that runs
alongside them. `RECOVERING` means "replaying persisted log / waiting to catch up before serving".
Each node reports: id, Raft role, leader id, term, membership, last heartbeat, health, commit/applied
index, match index per follower (on the leader), eligibility.

Stable identity: the id comes from configuration (never from an IP). On first start the node writes
`/data/node.id`; on later starts it **refuses to boot** if the volume belongs to another id.

### 6.2 Consensus (Raft)

A scoped but real Raft, following the paper (Ongaro & Ousterhout 2014) and the thesis for PreVote and
leadership transfer:

- Persistent `currentTerm`, `votedFor` (written to a temp file, `fsync`, atomic rename) **before** answering any RPC that changes them.
- Append-only log file with per-record CRC32, `fsync` before acknowledging; truncation on conflict.
- RequestVote with the up-to-date-log check; AppendEntries with `prevLogIndex/prevLogTerm` consistency check, fast backtracking by conflict term.
- Randomized election timeout **1500–3000 ms**, leader heartbeat **250 ms** (generous because of GC pauses and Docker Desktop on a laptop).
- Commit only by majority of the fixed voter set, and only entries **of the current term** directly (prior-term entries are committed indirectly). A new leader appends a `NOOP` first.
- `commitIndex`, `lastApplied`, a single apply thread feeding a deterministic state machine.
- **CheckQuorum**: a leader that has not heard from a majority within one election timeout steps down. This is how a minority leader stops being "active".
- **PreVote**: a node first asks whether it could win before incrementing its term, so a follower that was isolated does not disrupt the cluster when it comes back.
- **Leadership transfer** (`TimeoutNow`) for the "controlled failover" button.
- **Snapshots + InstallSnapshot**, taken at job boundaries (see 6.4).
- Membership is a fixed 3-voter configuration stored in the log's first entry. The code has a `MembershipConfig` type so a safe change protocol (single-server change, learners first) can be added later. **Not implemented in 2.0 scope unless you ask.**

Transport: a small binary protocol over TCP (port 7000), one connection per peer pair with reconnect,
length-prefixed frames, read and connect timeouts. Behind a `ConsensusTransport` interface with an
**in-memory implementation** for tests that can drop, delay, duplicate and partition messages
deterministically (seeded).

Why not RMI for Raft: RMI calls block without a read timeout unless a global JVM property is set; its
connection reuse and distributed GC make partition behaviour hard to reason about; and RMI cannot be
replaced by an in-memory fake for deterministic tests. RMI stays where the course needs it (workers).

Not Raft: worker heartbeats and assignments are **not** consensus traffic (see D1).

Code structure deviation from the suggested list: Raft's role, term, log and commit state are tightly
coupled. I propose one core `RaftNode` guarded by a single lock (as the paper presents it), with
`PersistentState`, `RaftLog`, `ElectionTimer`, `ReplicationSender` (one per follower) and
`QuorumMonitor` (the suggested *LeaderLeaseManager*, renamed because it is CheckQuorum, not a
time-based read lease) as separate classes. Splitting election/voting/replication into managers that
share mutable state would make the safety argument harder, not easier.

### 6.3 Split-brain argument (what is guaranteed)

- At most one leader per term (majority vote, `votedFor` persisted).
- Only entries replicated on a majority are committed; a leader cut off in a minority commits nothing new and steps down within one election timeout (CheckQuorum).
- **Authoritative = committed.** Tile completion, job creation/pause/resume/cancel/completion only take effect when committed.
- Assignments issued by a leader carry `(term, assignmentId)`. A result is accepted only by the leader **of that same term**, for an assignment it still holds. Results from an older term are rejected, even if correct.
- A leader only hands out new assignments while its quorum is fresh (heard from a majority within the election timeout). There is still a window of up to one election timeout where an isolated old leader may hand out assignments; those results can never be committed and are recomputed. This is documented, not hidden.
- A restarted old leader comes back as a follower with its persisted term; it learns the new term from the first message it receives.

### 6.4 Replicated journal and recovery

Entries (each with index, term, type, job id, tile/worker id, assignment id, payload, timestamp-for-display):

| Entry | Payload | Effect when applied |
|---|---|---|
| `NOOP` | – | new leader's first entry |
| `CONFIG` | voter list | membership (first entry) |
| `JOB_CREATED` | name + merged settings | job queued; id = entry index |
| `JOB_STARTED` | start time | job becomes current |
| `TILE_COMPLETED` | tile id, assignment id, worker id, assignment term, deflate-compressed iteration counts | first one per tile wins; later ones are counted as duplicates (deterministic on every replica) |
| `WORKER_REGISTERED` / `WORKER_FAILED` / `WORKER_RECOVERED` | worker id | history and timeline only (liveness itself is leader soft state) |
| `JOB_PAUSED` / `JOB_RESUMED` / `JOB_CANCELLED` | – | scheduling stops/continues/aborts |
| `JOB_COMPLETED` | duration, tiles per worker | final PNG written, snapshot taken |

Every replica applies `TILE_COMPLETED` into its own iteration buffer, so **any node that becomes leader
already has the image**. Recovery after failover is: rebuild the pending queue from "not completed",
invalidate all old assignments, wait for workers to find the new leader, continue.
Recovery after a full restart: load snapshot, replay the log, same as above.

Snapshots are taken when a job completes or is cancelled. At that point the state is small (job history,
next job id), so the tile payloads of finished jobs are dropped from the log. During a job the log grows
with that job's tiles (about 2–10 MB compressed for the default 1600×1200; tens of MB for the 6000×6000
benchmark). That is the main cost of real replication; measured in Phase 8.

Task state machine on the leader:

```
PENDING ─assign─► ASSIGNED ─worker acks─► PROCESSING ─result validated + committed─► COMPLETED
ASSIGNED/PROCESSING ─worker dead | ack timeout | leader change─► PENDING (counted as REASSIGNED)
any other transition ─► rejected (IllegalStateException, logged, counted)
```

`PROCESSING` is real: the worker confirms it received the tile (one cheap RMI call, `taskStarted`).
An `ASSIGNED` tile with no confirmation after 5 s is requeued (covers a lost RMI reply).
Worker heartbeats also list the worker's current assignment, which **fixes the fast-restart bug**:
a restarted worker reports no assignment, so its old tile is requeued at once.

Result validation on TCP (protocol v2: magic, version, job id, tile id, assignment id, term, w, h, len,
data; **plus a 1-byte reply**: `ACCEPTED`, `DUPLICATE`, `STALE`, `NOT_LEADER`, `INVALID`):
job exists and is running → tile matches → assignment id known, for this worker and tile → term equals
the leader's current term → tile not completed → propose `TILE_COMPLETED`. The worker does **not** wait
for the commit (throughput); if the leader dies before committing, the tile is recomputed. Guarantee:
**at-least-once computation, exactly-once acceptance.** No exactly-once computation is claimed.

### 6.5 Leader discovery (workers and dashboard)

- Workers get a bootstrap list: `--cluster hydra-master-a,hydra-master-b,hydra-worker1`.
- Every voter binds `MasterService` in its own RMI registry. Calls to a non-leader throw `NotLeaderException(leaderId, leaderHost)`; a new `leaderInfo()` method returns `(leaderId, term, host)`.
- The worker tries the hinted leader first, then the bootstrap list; on any RMI or TCP failure it re-runs discovery. RMI gets a read timeout (`sun.rmi.transport.tcp.responseTimeout`) so a partition cannot block it.
- The dashboard does the same over HTTP (`/status` on each node).

### 6.6 Unified Control Center

`hydra-dashboard`: a separate, **stateless** Java process (`com.sun.net.httpserver.HttpServer`) on
`http://localhost:8080`, replacing the nginx viewer:
- polls every node's internal HTTP API (`:8081`, about every 500 ms; the leader's tile table and events incrementally), follows the leader;
- proxies a fixed, whitelisted set of PromQL queries to Prometheus (no free-form query endpoint);
- pushes updates to browsers with SSE: monotonically increasing event ids, `Last-Event-ID` resume, a full snapshot when the client is too far behind, heartbeat comments every 15 s, a bounded ring buffer (1000 events), a cap on connected clients, and dead clients removed on write failure;
- serves the UI: plain HTML/CSS/JS, no framework. The tile grid is drawn on a `<canvas>` (3600 tiles in the benchmark size; DOM cells would be too slow).

If the dashboard stops, the cluster keeps rendering. Jobs can also be submitted without it through a
small CLI (`hydragrid.tools.Submit`), used by Compose and `benchmark.sh`.

Node HTTP API (`:8081`, internal): `GET /status`, `/job`, `/tiles`, `/events?after=`, `/metrics`
(Prometheus text format, hand-written, no library), `/image/partial.png`; leader-only
`POST /admin/jobs`, `/admin/jobs/{pause,resume,cancel}`, `/admin/transfer-leadership`.
Followers answer leader-only calls with `409` plus the leader id.

Public dashboard API: as in the spec (`/api/cluster`, `/api/nodes`, `/api/nodes/{id}`,
`/api/jobs/current`, `/api/jobs/current/tiles`, `/api/metrics`, `/api/events`,
`/api/events/stream`, `/api/leadership`, `POST /api/jobs/{start,pause,resume,cancel}`,
`POST /api/cluster/failover`). POST bodies are validated against the same rules as `JobConfig`.
Destructive calls require `{"confirm": true}` and a UI confirmation dialog.
The dashboard port is published on **127.0.0.1 only**, and there is no authentication (documented as a
lab assumption).

Old viewer: the current `viewer/index.html` behaviour (1 s polling, swap after decode, file time) is
kept at `/viewer` during the migration.

### 6.7 Monitoring and alerts
- Prometheus additionally scrapes every node's `/metrics`: role, term, commit index, tiles completed/pending/processing, results accepted/duplicate/stale, tiles per second, election count.
- Grafana keeps its dashboard; container names in the queries are updated, and a "Leader" panel is added.
- `alert.sh` keeps `WORKER_DOWN` and `HIGH_CPU`; it gets `NODE_DOWN` for the two master containers and `NO_LEADER` (from the new metrics) through the same `send_alert()`.

---

## 7. Proposed Java package structure

```
src/hydragrid/
  Args, SyslogLogger, Task, MasterService         (kept; MasterService gains leaderInfo, taskStarted)
  fractal/                                         (unchanged)
  render/      Palette (moved, unchanged), TileCodec (deflate shorts), ImageStore (iteration buffer → PNG, atomic write)
  config/      ClusterConfig, NodeConfig, NodeIdentity
  consensus/   RaftNode, Role, PersistentState, RaftLog, FileRaftLog, MemoryRaftLog, LogEntry,
               MembershipConfig, ElectionTimer, ReplicationSender, QuorumMonitor, StateMachine, Snapshot,
               ConsensusTransport, TcpTransport, InMemoryTransport, messages/ (RequestVote, AppendEntries,
               InstallSnapshot, TimeoutNow, PreVote)
  journal/     ClusterStateMachine, EventType, JobRecord, JobSpec (from JobConfig), JournalCodec
  scheduler/   Scheduler (leader-only), Assignment, TileState, TileStateMachine, StaticBands
  node/        NodeMain, NodeRuntime, WorkerGateway (MasterService impl), ResultReceiver (v2),
               ComputeLoop (from Worker), LeaderDiscovery, NodeHttpServer, NodeMetrics, EventLog
  worker/      Worker (thin main: compute-only node; kept so existing commands keep working)
  dashboard/   DashboardServer, ClusterPoller, EventHub (SSE), PrometheusClient, Json (minimal writer/parser)
  tools/       Submit, VerifyImage
  master/      MasterServer (legacy single-master mode, kept until Phase 4 is verified, see D5)
web/           dashboard index.html, app.css, app.js
test/hydragrid/...   tests; test/TestRunner.java (tiny runner, no JUnit)
scripts/chaos/       fault-injection scripts (docker stop/kill, network disconnect)
```

Testing without external libraries: a ~100-line runner (`test.sh` compiles `src` + `test` with
`javac` and runs every `*Test` class, reporting pass/fail and a non-zero exit code). JUnit would be an
external dependency, so I do not plan to use it.

Size estimate (honest): consensus 1800–2300 lines, journal + scheduler 800, node + worker 900,
dashboard backend 900, frontend 1200 (HTML/CSS/JS), tests 1500–2000. Total Java ≈ 6–7k lines.

## 8. Proposed Docker topology

| Service / container | Image | Networks | Ports (host) | Volume | Restart | Health check |
|---|---|---|---|---|---|---|
| `master-a` / `hydra-master-a` | hydragrid-java | cluster, infra | – | `node-a-data:/data` | unless-stopped | HTTP `/status` via bash `/dev/tcp` (does not rely on curl being in the JRE image) |
| `master-b` / `hydra-master-b` | hydragrid-java | cluster, infra | – | `node-b-data:/data` | unless-stopped | same |
| `worker1` / `hydra-worker1` | hydragrid-java | cluster, infra | – | `worker1-data:/data` | unless-stopped | same |
| `worker2`, `worker3` / `hydra-worker2/3` | hydragrid-java | cluster, infra | – | – | unless-stopped | same |
| `dashboard` / `hydra-dashboard` | hydragrid-java | cluster, infra | `127.0.0.1:8080:8080` | – | unless-stopped | same |
| `submit` (one-shot) | hydragrid-java | cluster | – | – | no | – |
| rsyslog, cadvisor, prometheus, grafana, alerts | unchanged | infra | unchanged | unchanged | unless-stopped | – |
| `viewer` (nginx) | removed in Phase 6 | | | | | |

- **Names:** I keep `hydra-worker1..3` (not `hydra-worker-1`) because `alert.sh`, Grafana, `benchmark.sh`, `DEMO.md` and the v1 demo command `docker stop hydra-worker2` use them.
- **Two networks:** `cluster` (Raft, RMI, TCP, dashboard) and `infra` (syslog, metrics). A partition test is `docker network disconnect hydragrid_cluster hydra-master-a`. The isolated node can still log to rsyslog, so you can watch it step down in the central logs.
- **Named volumes** (not bind mounts) for Raft data: `fsync` through Windows bind mounts is slow.
- `./output` stays a bind mount, written only by the current leader, from committed state.
- `restart: unless-stopped`: `docker stop` still means "this node is dead" for demos; a crashed JVM comes back on its own.
- Memory limits about 768 MB per Java node (the 6000×6000 image is 144 MB as `int` RGB plus 72 MB of iteration buffer). **No CPU limits**, so benchmark numbers stay comparable with v1.
- `HYDRA_ARGS` keeps working: the one-shot `submit` service submits it, and the default `docker compose up -d` renders the same 3 presets as v1.
- Multi-host later: every address comes from `cluster.properties` (`node-a=host:port,...`), nothing depends on Docker DNS beyond that file.

**Failure domains (stated in the docs):** this deployment demonstrates **process-level and
container-level** failover plus **simulated network partitions** on one Docker host. It does **not**
provide host-level high availability: if the laptop or the Docker VM dies, everything stops.

---

## 9. Implementation risks

| # | Risk | Mitigation |
|---|---|---|
| R1 | Subtle Raft bugs (commit of prior-term entries, truncation, persistence ordering) | in-memory transport; randomized seeded tests (hundreds of runs) checking the 5 Raft invariants after every step; persistence-before-reply rule tested with simulated crashes |
| R2 | `fsync` cost on Docker Desktop | named volumes; group commit (batch many tile completions per `fsync`) |
| R3 | Log volume from tile payloads (benchmark size) | deflate; snapshots at job boundaries; memory limits; measured in Phase 8 |
| R4 | RMI blocking during partitions | `responseTimeout` + connect timeout; partition test in Phase 4 |
| R5 | Benchmark regression (replication overhead) | rerun the v1 benchmark in Phase 8, report both tables honestly |
| R6 | `docker network disconnect` side effects (DNS, new IP on reconnect) | DNS TTL is already 5 s; the chaos scripts check reconnection explicitly |
| R7 | Scope: about 6× the current code for one student | each phase ends in a working, demoable system; the v1 demo keeps working at each step |
| R8 | Scripts and docs hard-coding `hydra-master` (§4) | each phase lists and updates the affected files |
| R9 | Elapsed time across failover uses wall clocks of different nodes | fine on one host (same clock); documented as an assumption for multi-host |
| R10 | Dashboard SSE with the JDK `HttpServer` (one thread per stream) | client cap, bounded buffers, write timeouts |

---

## 10. Phase-by-phase plan

Each phase ends with: build (`-Xlint:all`, zero warnings), unit tests, regression tests, a Docker run,
the diff reviewed, docs updated, and a report with what was verified and what is still open.

| Phase | Content | Exit criteria (all actually run) |
|---|---|---|
| **1. Safety net + identities** | `test.sh` + runner; **regression tests in the repo**: pixel identity of the 8 presets against an in-process reference, all 5 fractals, all 4 palettes, dynamic and static mode, duplicate/late results; a test reproducing the fast-restart bug; `ClusterConfig`, node identity file, `/status` + `/metrics` HTTP on the existing master and workers; RMI read timeout | all tests green on v1 code; v1 demo unchanged |
| **2. Raft core** | consensus package, in-memory transport, file persistence, PreVote, CheckQuorum, transfer, snapshots | consensus test list of the spec, plus randomized invariant runs; no rendering involved yet |
| **3. Journal + state machine** | journal entries, `ClusterStateMachine`, tile codec, recovery from snapshot + log | replay = same image bytes; crash/restart tests in-process |
| **4. Integration** | `NodeMain`, `TcpTransport`, Scheduler with assignments/leases, protocol v2, leader discovery, new Compose services, `Submit`, `benchmark.sh` + scripts updated | the v1 regression tests pass on the cluster; kill leader mid-render → image identical; old leader restart; partition of leader / follower; duplicate and stale results rejected |
| **5. Dashboard backend** | `DashboardServer`, poller, SSE hub, API, Prometheus client | API tests, SSE reconnect with `Last-Event-ID`, dashboard restart during a render |
| **6. Dashboard frontend** | UI (overview, live image, tile grid, topology, performance, timeline, controls); nginx viewer retired | checked in the browser during a render, a failover and a dashboard restart |
| **7. Observability** | node `/metrics` in Prometheus, Grafana panels updated, `NODE_DOWN` / `NO_LEADER` alerts | alerts fire for real in `alerts.log` and central rsyslog |
| **8. Chaos + benchmark** | `scripts/chaos/*` for the 8 scenarios, a recorded results table (detection, election, recovery time, lost tasks, duplicates, image correct); benchmark rerun | table filled from real runs |
| **9. Docs + demo** | README update (preserving v1 content), ARCHITECTURE, CONSENSUS, DASHBOARD, TESTING, DEMO (3-minute + long technical) | all links checked; the 3-minute demo rehearsed end to end |

## 11. Feature-preservation checklist

| v1 feature | Verified by (from Phase 1 on) |
|---|---|
| 5 fractals, unchanged algorithms | regression test vs reference + `git diff` shows `fractal/` untouched |
| 4 palettes, 8 presets | regression test renders each preset, pixel compare |
| Pixel-identical distributed output | `VerifyImage` against single-process render |
| Dynamic and static scheduling | scheduler tests + benchmark |
| Heartbeat 2 s, worker death detected in ~6 s, reassignment | scheduler test + chaos script `stop-worker` |
| Worker rejoins mid-job | chaos script `restart-worker` |
| RMI for coordination, TCP for tile data | kept (protocol v2, same transport) |
| Atomic PNG publication (`tmp` + `ATOMIC_MOVE`) | kept in `ImageStore` |
| Live view of `partial.png` at :8080 | `/viewer` route, then the dashboard |
| `HYDRA_ARGS` and default 3-preset run | `submit` service |
| rsyslog per-host files | check `central-logs/` after a run |
| Prometheus, cAdvisor, Grafana dashboard | dashboard panels show data |
| `WORKER_DOWN`, `HIGH_CPU` alerts (file + syslog) | chaos run |
| Cron cleanup (`cleanup_logs.sh`) | unchanged; manual run |
| Benchmark script + chart | rerun in Phase 8 |
| `run-local.sh` without Docker | updated to start 3 voters + 2 workers on localhost with port offsets |
| Java 17, plain JDK, `build.sh`, no secrets, no `.env` | build check, `git ls-files` |

---

## 12. Decisions

**Settled on 2026-12-03:**

| # | Decision |
|---|---|
| D1 | Tile assignments are **leader-only soft state** (term + assignment id), not written to the Raft log. Finished tiles, jobs, pause/resume/cancel and worker registrations/failures are replicated. |
| D2 | **You commit yourself.** I never commit; at the end of each phase I give you the exact git commands. No broken code is handed over for `main`. |
| D3 | The dashboard offers **in-app actions only** (leadership transfer, pause/resume/cancel, crash a node's process with confirmation). Container stops and network partitions live in `scripts/chaos/`. No Docker socket in the dashboard. |
| D4 | **`hydra-worker1` is the third voter** (votes, can lead, computes when not leader). |
| D5 | Open, decided in Phase 4. |

The options as they were presented:

**D1. Are tile assignments written to the Raft log?**
- *Recommended:* **no.** Assignments are leader soft state stamped with `(term, assignmentId)`. On failover every old-term assignment is invalid anyway (rule 12), so replicating them costs one consensus round trip per tile and doubles the log for no recovery benefit. Completions, jobs, pauses, cancels, and worker registrations/failures **are** replicated. The dashboard still shows live assignments (from the leader).
- *Alternative:* replicate `TILE_ASSIGNED` / `TILE_STARTED` as the spec's list suggests (slower, larger log, same recovery result).

**D2. Git workflow.** Until now you commit yourself. The spec asks for small commits and nothing broken on `main`.
- *Recommended:* I work on a branch `hydragrid-2.0` and make small commits per step; you review and merge to `main` at the end of each phase.
- *Alternative:* keep the current rule (I never commit; I give you the commands at the end of each phase).

**D3. Fault injection from the dashboard.**
- *Recommended:* the dashboard only offers in-application actions (leadership transfer, pause/resume/cancel, and "crash this node's process" with confirmation). Container stops and network partitions run from `scripts/chaos/`. Giving the dashboard the Docker socket would give a web page root-equivalent control of your machine.
- *Alternative:* mount `/var/run/docker.sock` into the dashboard (read-write) for one-click `docker stop` / network partitions, with confirmations.

**D4. Third voter.**
- *Recommended:* `hydra-worker1` is the third voter (it also computes). It demonstrates the "worker becomes leader" requirement with no extra container.
- *Alternative:* a dedicated `hydra-master-c` voter that does not compute (cleaner separation, one more container, and worker promotion would wait for a membership change).

**D5 (can wait until Phase 4).** Once the HA cluster passes all v1 regression tests, should the legacy
single-master `MasterServer` be removed, or kept as a `--legacy` mode? I recommend removing it then, with
your approval, to avoid maintaining two schedulers.

Anything else ambiguous in the spec, I resolve as written above and list here for you to check:
- *Spec §5.3 "an additional voter-capable node"* → D4.
- *"Persistent recovery where feasible"* → full: Raft state, log, snapshots on named volumes; the image is rebuilt from replicated iteration data, not from PNG files.
- *Dashboard metrics "per node"* → from cAdvisor (per container) and node `/metrics`. Disk "utilization" is Docker disk usage plus per-container I/O, the same data Grafana has today.

---

## Progress

| Phase | Status |
|---|---|
| 0. Audit + proposal | done (this document) |
| 1. Safety net + identities | **done, 2026-12-03**, see below |
| 2–9 | not started |

### Phase 1 report
- **Tests in the repo:** `test.sh` + a plain-JDK runner; 9 test classes, 26 tests. All pass on the local JDK (25, compiled `--release 17`) and on `eclipse-temurin:17-jdk` in Docker.
- **Regression baseline:** golden checksums for the 5 fractals, 4 palettes and 8 presets (recorded from `ad992cb`); real multi-JVM renders pixel-identical to a single-process reference (8 presets dynamic, 2 static); worker kill mid-render.
- **Bug fixed** (found in the Phase 0 audit): a worker restarting within the 6 s heartbeat timeout lost its in-progress tile and the job hung forever. Reproduced first: the master stopped at `99/100` tiles. Fixed in `MasterServer.registerWorker()`. Verified again with `docker restart hydra-worker2` during a 6000×6000 render (finished, pixel-identical).
- **Timeouts:** RMI reply timeout 10 s and handshake timeout 3 s for workers (`Net`); 30 s read timeout per tile upload on the master.
- **Node status:** `/status` and `/metrics` on master and workers (port 8081), scraped by Prometheus (job `hydragrid`); `--data` + `node.id` identity check.
- **Deviation from the plan:** `ClusterConfig` (the cluster address file) moved to Phase 4, where it is first used together with the new Compose services. Writing it now would only add unused code.
- **Known limitation, kept for Phase 4:** a worker blocked *writing* a tile upload to a partitioned master is only released by TCP's own retransmission timeout (Java has no write timeout on blocking sockets). Phase 4's partition tests will cover it.
