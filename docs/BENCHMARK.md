# Benchmark: jodoo vs Odoo 19

Reproducible HTTP/JSON-RPC ORM benchmark on one aligned dynamic model. This measures the
server-side CRUD/domain-evaluation path only; it does not measure web client rendering,
browser time, installation, or full ERP workloads.

## 1. Environment

| Component | Value |
| :--- | :--- |
| Host | macOS 26.6.2, Apple M5 Pro, Docker 29.8.2 (OrbStack) |
| JVM | OpenJDK 17.0.4.1 LTS |
| jodoo (memory) | `./run-server.sh --no-compile --set server.port=8190` (`MemoryStore`) |
| jodoo (JDBC) | `java -cp out:postgresql-42.7.4.jar jodoo.host.JodooServerMain --jdbc-url jdbc:postgresql://127.0.0.1:8192/bench --jdbc-user bench --jdbc-password bench --set server.port=8193` (`JdbcStore`) |
| PostgreSQL | `postgres:16` (16.16), container `jodoo-bench-pg`, `127.0.0.1:8192` |
| Odoo | `odoo:19.0`, server version `19.0-20261102`, container `jodoo-bench-odoo`, `127.0.0.1:8191`, database `odoo19bench`, `-i base --without-demo=all` |
| JDBC driver | `org.postgresql:postgresql:42.7.4` (runtime only, not bundled) |

All three targets share the same host and the same logical model `x_benchmark.item`
with fields `x_name` (char), `x_amount` (integer), `x_state` (selection `open`/`done`).
Each target is seeded with 300 rows before measurement; one persistent HTTP/1.1
connection per target is reused for all calls.

## 2. Method

`scripts/bench_vs_odoo.py` (Python standard library only) sends the same JSON-RPC
envelope to each target:

* jodoo: `POST /jsonrpc`
* Odoo: `POST /web/dataset/call_kw` with an authenticated `session_id` cookie from
  `/web/session/authenticate` (`admin` / `admin`, uid 2)

Shared calls: `create([vals])`, `read([ids, fields])`,
`search_read([domain, fields], {"limit": 100})` (range domain),
`search_read` with an equality `x_state` domain, `search_read` with a selective
point equality `x_amount` domain, `search_count([domain])`,
`write([ids, vals])`, `unlink([ids])`, `search([domain], {"limit": 10000})`.

Before timing, the script clears leftover rows and performs 10 `search_read`
warmup calls. Each reported number is the median of 20 iterations
(`write_batch_100` and `unlink_batch_10`: 5 iterations). `unlink_batch_10`
creates its 10 temporary rows outside the timed window so only `unlink` is measured.
Full `min`/`mean`/`median`/`p95`/`max` samples are written by `--json-out`.

Command used for the reported run:

```bash
python3 scripts/bench_vs_odoo.py \
  --targets jodoo-mem,jodoo-jdbc,odoo19 \
  --rows 300 --iters 20 \
  --json-out out-test/bench-jodoo-vs-odoo19-final.json
```

Odoo model setup (one-time; Odoo requires `x_` prefixed custom models and
`ir.model.fields.model_id` plus an `ir.model.access` grant followed by a server
restart to clear `_get_allowed_models` ormcache; ids vary per database):

```text
ir.model.create("x_benchmark.item")
ir.model.fields.create x_amount (integer, model_id=<model id>)
ir.model.fields.create x_state  (selection open/done, model_id=<model id>)
ir.model.access.create (model_id=<model id>, full read/write/create/unlink)
docker restart jodoo-bench-odoo
```

jodoo model setup (one-time per server instance):

```bash
curl -H 'Content-Type: application/json' -d '{
  "action":"add_model","model":"x_benchmark.item","rec_name":"x_name",
  "fields":[{"name":"x_name","type":"char"},
            {"name":"x_amount","type":"integer"},
            {"name":"x_state","type":"selection","selection":["open","done"]}]
}' http://127.0.0.1:8190/admin
# same payload against http://127.0.0.1:8193/admin for the JDBC instance
```

## 3. Results

Median latency in ms (throughput in ops/s based on median), measured after the
R13 JDBC optimizations:

| Operation | jodoo-mem | jodoo-jdbc | Odoo 19 |
| :--- | ---: | ---: | ---: |
| `create_single` | 0.289 (3458.0) | 2.667 (374.9) | 2.344 (426.6) |
| `read_batch_100` | 0.492 (2032.0) | 1.431 (698.7) | 1.603 (624.0) |
| `search_read_limit_100` | 1.032 (969.4) | 2.265 (441.4) | 1.529 (653.9) |
| `search_count` | 0.835 (1197.6) | 2.445 (408.9) | 1.174 (851.5) |
| `write_batch_100` | 0.462 (2165.1) | 2.048 (488.2) | 3.616 (276.5) |
| `unlink_batch_10` | 0.564 (1773.8) | 9.657 (103.5) | 3.424 (292.1) |

### Before / after R13 (jodoo-jdbc median ms)

| Operation | Before | After | Speedup |
| :--- | ---: | ---: | ---: |
| `create_single` | 418.754 | 2.667 | 157x |
| `read_batch_100` | 489.635 | 1.431 | 342x |
| `search_read_limit_100` | 579.579 | 2.265 | 256x |
| `search_count` | 512.967 | 2.445 | 210x |
| `write_batch_100` | 471.044 | 2.048 | 230x |
| `unlink_batch_10` | 437.453 | 9.657 | 45x |

### Interpretation

* **jodoo-mem is 1.4–3.5x faster than Odoo 19** on this workload, with the
  largest advantage on writes (`write_batch_100` 0.462 ms vs 3.616 ms;
  `unlink_batch_10` 0.564 ms vs 3.424 ms).
* **jodoo-jdbc is now within ~1.2–2.1x of Odoo 19** on five of six operations,
  and faster on `read_batch_100` and `write_batch_100`. Only `unlink_batch_10`
  remains ~2.8x slower (9.657 ms vs 3.424 ms) because `Env.unlinkCascade` still
  calls `store.ids(model)` once per model per deleted record to check o2m/m2o
  referential integrity.

A follow-up R2 run after precomputing `requiredFields` and `incomingReferences`
in `Registry` (`out-test/bench-jodoo-vs-odoo19-r2.json`) reduced `jodoo-mem`
`unlink_batch_10` from 0.564 ms to **0.245 ms** (2.3x), while `jodoo-jdbc`
stayed at ~10 ms: its remaining cost is `store.ids(owner)` round trips per
referencing field per deleted record. An operation-scoped id-list cache was
trialled and reverted because deletes invalidate it too frequently to help.

A follow-up R1 run after switching `MemoryStore` to immutable copy-on-write rows
and adding `Store.getField` (`out-test/bench-r1-mem.json`, 300 rows / 20 iterations,
warmed JVM) measured `jodoo-mem` medians: `create_single` 0.164 ms,
`read_batch_100` 0.423 ms, `search_read_limit_100` 0.342 ms,
`search_count` 0.234 ms, `write_batch_100` 0.277–0.429 ms,
`unlink_batch_10` 0.175 ms. Reads and domain queries improved roughly 2–4x
versus the pre-R1 table above while write and unlink latency stayed in the
same range; full suite 639 Java / 96 JS PASS.

A follow-up R3 run after adding `(model, field)` equality indexes to `MemoryStore`
and `Domain.candidates` (`out-test/bench-r3-mem.json`, 300 rows / 20 iterations,
warmed JVM) measured `jodoo-mem` medians: `create_single` 0.159 ms,
`read_batch_100` 0.372 ms, `search_read_limit_100` 0.345 ms,
`search_read_state_open` 0.370 ms, `search_read_point_lookup` **0.160 ms**
(2.2x faster than the 300-row range scan), `search_count` 0.249 ms,
`write_batch_100` 0.395 ms, `unlink_batch_10` 0.185 ms. The index only narrows
equality/`in` conjuncts; all candidates still pass full domain and record-rule
evaluation; full suite 640 Java / 96 JS PASS.

A follow-up R4 run against PostgreSQL 16 with parameterised JSONB candidate
lookups (`out-test/bench-r4-jdbc.json`, 300 rows / 20 iterations) measured
`jodoo-jdbc` medians: `create_single` 2.436 ms, `read_batch_100` 1.298 ms,
`search_read_limit_100` 2.730 ms, `search_read_state_open` 3.329 ms,
`search_read_point_lookup` **1.613 ms**, `search_count` 1.870 ms,
`write_batch_100` 1.993 ms, `unlink_batch_10` 8.815 ms. A separate
`jodoo_field_index` table was trialled first and reverted because maintaining it
on every row write and undo replay raised `create_single` to 5.137 ms and
`unlink_batch_10` to 20.734 ms; the maintenance-free JSONB query keeps write
cost flat while narrowing equality lookups and cascade candidate checks.
Full suite 641 Java / 96 JS PASS.

### Root cause of the original JDBC cost and the R13 fix

Before R13, `RpcServer.handleJsonRpc` called `Env.bootstrap(reg, store, uid, acl)`
on **every** request. `Env.bootstrap` iterated every non-abstract model, called
`store.ids(model)` for each, and scanned existing rows for default values:

* **2,195 `JdbcStore` calls per bootstrap**: 2,143 `get` + 52 `ids`.
* Each call borrowed a `Connection` (`testOnBorrow=true`, `Connection.isValid(2)`)
  and executed a `PreparedStatement`; measured `Env.bootstrap` was **462.52 ms**
  steady state (860 ms cold), matching the ~420–580 ms per-RPC JDBC latency.
* Raw `SELECT 1`: 0.212 ms; `Connection.isValid(2)`: 0.226 ms;
  `JdbcStore.get`: 0.858 ms; `DriverManager.getConnection`: 24.238 ms, so the
  bottleneck was call count, not connection creation (`borrow=122, return=122`).

R13 removed that fixed cost with three changes:

1. `BootstrapLedger` (instance-scoped to `RegistryManager`) records which
   `(Registry, Store)` pairs have been settled; HTTP entry points pass it to
   `Env.bootstrap`, so a generation's default/compute backfill runs once per
   store locally and a new generation always re-settles.
2. `Store.getAll(model, ids)` adds a batch read with a single parameterised
   `SELECT id, data FROM jodoo_record WHERE model=? AND id IN (...)` per 500-id
   chunk in `JdbcStore`; `MemoryStore` overrides it with direct shared immutable views (R1).
3. `Env` uses operation-scoped batched prefetch (cleared at the end of each
   `search`, `searchCount`, `searchRead`, `readGroup`, `read(ids, fields)`,
   `write` and `unlink`) so domain evaluation, reads, writes and cascade checks
   reuse rows without ever exposing a stale row cache across Env operations.

### Hot-path compilation, read folding and direct dispatch (10x goal)

`Domain.compile` compiles prefix domains once into an immutable node tree instead of
re-parsing tokens for every candidate id, and reads non-relational local fields as a
single value without `Values.path` or stream allocation. `Env.read` skips ACL list
allocations for superusers; `readRaw` collapses two cache lookups into one;
`Env.search`, `Env.searchCount` and `Env.searchRead` share one effective-domain compile
and prefetch pass; `Env.State` caches the last prefetched table. `Json.stringify`
escapes safe string runs with `append(s, from, to)` and sizes its buffer from the
result collection; `Json.Parser.number` uses an `int` fast path. `JodooServer.readBody`
reads known-length bodies with `readNBytes`, and opt-in
`server.directDispatch=true` binds the JDK `HttpServer` executor to `acceptPool` and
serves on that thread with no dispatch-pool handoff.

JVM-only steady-state `RpcServer.handleJsonRpc` (300 seeded rows, 5,000 iterations,
`out-test/prof/Prof11.java`):

| Case | Before | After |
| :--- | ---: | ---: |
| `search_count` `x_amount >= 150` | 0.03683 ms | 0.01429 ms |
| `search_read` `x_state = open`, limit 100 | 0.07425 ms | 0.04675 ms |
| `read` 100 ids x 3 fields | 0.03458 ms | 0.02513 ms |

Raw HTTP loopback over one reused socket (`out-test/prof/measure_socket.py`):
`count150` ~0.07–0.09 ms, `read100` ~0.08–0.10 ms, `state100` ~0.11–0.14 ms.
`com.sun.net.httpserver` plus the Python `http.client`/JSON client contribute a
~0.16 ms fixed per-call floor to both targets.

Aligned 10-round aggregated medians (`out-test/bench-long-*.json`, 300 rows,
20 iterations per round, `server.directDispatch=true`; reproduce with
`--warmup-rounds 2 --rounds 10`):

| Operation | jodoo-mem median ms | Odoo 19 median ms | Speedup |
| :--- | ---: | ---: | ---: |
| `create_single` | 0.112 | 3.128 | 27.93x |
| `read_batch_100` | 0.182 | 1.919 | 10.54x |
| `search_read_limit_100` | 0.208 | 1.865 | 8.97x |
| `search_read_state_open` | 0.216 | 1.742 | 8.05x |
| `search_read_point_lookup` | 0.092 | 1.498 | 16.28x |
| `search_count` | 0.117 | 1.418 | 12.07x |
| `write_batch_100` | 0.142 | 3.844 | 26.98x |
| `unlink_batch_10` | 0.132 | 3.578 | 27.10x |

Geometric mean **15.33x**; 6 of 8 operations are at or above 10x. The two 100-row
`search_read` cases remain at 8.05–8.97x end-to-end because ~0.16 ms of jodoo's
~0.21 ms latency is the shared HTTP/JSON client floor, while the JVM server-side
`handleJsonRpc` cost is 0.047 ms versus Odoo's ~1.7 ms (~36x). Starting with
`-Dsun.net.httpserver.nodelay=true` and serving directly on the selector thread
(`Runnable::run`) were both measured and reverted: neither reduced raw loopback
latency and both reduced concurrency. Full suite: 652 Java / 96 JS PASS.

## 4. Fairness and limits

* **Different storage models**: Odoo 19 stores each model in PostgreSQL columns;
  `JdbcStore` uses one `jodoo_record(model, id, data TEXT)` table with JSON rows
  and no per-model DDL. jodoo-mem uses a `HashMap` and is not durable.
* **Auth overhead**: Odoo requests validate a `session_id` cookie and resolve
  `res.users` context per call; jodoo `/jsonrpc` accepts an optional caller uid
  with no session lookup. This favours jodoo in absolute numbers.
* **Workload scope**: 3-field dynamic model, 300 rows, single sequential client,
  no concurrency, no attachments, no mail/tracking/compute/inherited models,
  no UI/network payload rendering, no Odoo middleware caches warmed by a
  real browser session.
* **Shared host**: all containers and JVMs ran on the same M5 Pro; CPU and
  network contention cause run-to-run variance (see the two-target run above).
* **Warmup**: 10 warmup `search_read` calls are not enough to warm every Odoo
  ormcache entry (e.g. field metadata), so Odoo write numbers include some
  first-use overhead.

The numbers are therefore a comparison of these specific configurations on
this specific workload, not a general statement about all ERP workloads.

## 5. Cleanup

The benchmark containers and processes are temporary and should be removed
after collecting results:

```bash
docker rm -f jodoo-bench-odoo jodoo-bench-pg
docker network rm jodoo-bench-net
```

Stop the background jodoo servers (`8190` memory, `8193` JDBC) with Ctrl+C or
the corresponding task stop command.
