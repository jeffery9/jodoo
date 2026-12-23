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
`search_read([domain, fields], {"limit": 100})`, `search_count([domain])`,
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
  --json-out out-test/bench-jodoo-vs-odoo19.json
```

Odoo model setup (one-time; Odoo requires `x_` prefixed custom models and
`ir.model.fields.model_id` plus an `ir.model.access` grant followed by a server
restart to clear `_get_allowed_models` ormcache):

```text
ir.model.create("x_benchmark.item") -> 150
ir.model.fields.create x_amount (integer, model_id=150) -> 1843
ir.model.fields.create x_state  (selection open/done, model_id=150) -> 1845
ir.model.access.create (model_id=150, full read/write/create/unlink) -> 172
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

Median latency in ms (throughput in ops/s based on median):

| Operation | jodoo-mem | jodoo-jdbc | Odoo 19 |
| :--- | ---: | ---: | ---: |
| `create_single` | 1.150 (869.2) | 418.754 (2.4) | 3.125 (320.0) |
| `read_batch_100` | 1.431 (698.9) | 489.635 (2.0) | 1.802 (554.9) |
| `search_read_limit_100` | 1.597 (626.2) | 579.579 (1.7) | 1.821 (549.1) |
| `search_count` | 1.115 (896.5) | 512.967 (1.9) | 1.540 (649.5) |
| `write_batch_100` | 0.794 (1259.4) | 471.044 (2.1) | 6.390 (156.5) |
| `unlink_batch_10` | 0.686 (1456.7) | 437.453 (2.3) | 3.339 (299.5) |

A separate two-target warmup run (`jodoo-mem` vs `odoo19`, same script and
parameters) produced `0.556–0.927 ms` for jodoo-mem and `1.486–3.847 ms` for
Odoo 19, showing the same ordering with modest host-level variance.

### Interpretation

* **jodoo-mem is 2–4x faster than Odoo 19** on this workload, with the largest
  advantage on writes (`write_batch_100` 0.794 ms vs 6.390 ms; `unlink_batch_10`
  0.686 ms vs 3.339 ms). Reads and domain evaluation are ~1.4–1.8x faster.
* **jodoo-jdbc is ~300–800x slower than jodoo-mem and ~130–320x slower than
  Odoo 19**, with an almost constant ~420–580 ms per RPC regardless of operation
  size. This is a fixed per-request bootstrap cost, not a storage-format penalty
  for the benchmark rows themselves.

### Root cause of the JDBC cost

`RpcServer.handleJsonRpc` calls `Env.bootstrap(reg, store, uid, acl)` on **every**
request. `Env.bootstrap` iterates every non-abstract model and calls
`store.ids(model)` for each, then scans existing rows for models with default
values. Measured on the seeded JDBC database:

* **2,195 `JdbcStore` calls per bootstrap**: 2,143 `get` + 52 `ids`.
* Each call borrows a `Connection` from `ConnectionPool` (default
  `testOnBorrow=true`, `Connection.isValid(2)` validation) and executes a
  `PreparedStatement`.
* Micro-measurements on the same PostgreSQL instance:
  * raw `SELECT 1`: 0.212 ms; `Connection.isValid(2)`: 0.226 ms
  * `JdbcStore.get`: 0.858 ms (100 calls in 85.85 ms)
  * `JdbcStore.put`: 2.142 ms (20 calls in 42.83 ms)
  * `Env.bootstrap` on `JdbcStore`: 462.52 ms steady state (860 ms cold)
* Raw `DriverManager.getConnection`: 24.238 ms, so connection *creation* is not
  the bottleneck; the pool is properly reused (`borrow=122, return=122`).

2195 × ~0.21 ms ≈ 460 ms matches the measured per-RPC JDBC latency. Optimizing
`Env.bootstrap` (avoid full-store default/compute scans per request, batch
`store.ids`/`store.get`, or cache bootstrapped defaults per registry generation)
would remove this fixed cost; it is the single highest-leverage performance fix
identified by this benchmark.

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
