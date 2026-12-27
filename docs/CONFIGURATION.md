# Startup Configuration

## 1. Scope and Positioning

`jodoo.core.config.JodooConfig` (`src/jodoo/core/config/JodooConfig.java:27-256`) loads immutable startup settings for `JodooServer`, `Worker` and `RegistrySync` from UTF-8 Java `.properties` sources. It is a pure-JDK, zero-dependency bootstrap layer: it neither parses command-line arguments nor changes runtime model state, and it ships no `main` entry point (the host owns process startup).

Configuration is resolved once at startup into three immutable value objects, `ServerConfig` (`src/jodoo/core/http/ServerConfig.java:4-90`), `WorkerConfig` (`src/jodoo/core/worker/WorkerConfig.java:6-107`), and `RegistrySyncConfig` (`src/jodoo/core/config/RegistrySyncConfig.java:5-46`). All numeric ranges, non-blank strings, and boolean values are validated by the existing `Builder.build()` methods; the loader adds strict key-set, blank-value, and parse-error reporting with the offending key name. The shared handwritten builder convention is explained in `docs/ARCHITECTURE.md` §6.

## 2. Precedence and Resolution API

Resolution is a deterministic four-layer overlay (lowest to highest precedence):

1. **Builder defaults** — `ServerConfig.defaults()`, `WorkerConfig.defaults()`, and `RegistrySyncConfig` supply all 53 keys.
2. **Properties source** — a UTF-8 `.properties` file, `InputStream`, or in-memory `Properties`.
3. **Environment variables** — `JODOO_<UPPER_SNAKE_KEY>`, e.g. `JODOO_SERVER_PORT` for `server.port` (`JodooConfig.envKey`, `JodooConfig.java:132-136`).
4. **System properties** — the exact dotted key, e.g. `-Dserver.port=7070` (`JodooConfig.java:192-199`).

Only the 26 known keys are read from any layer; unknown environment or system properties are ignored, whereas unknown keys in a properties source are rejected. Every layer is trimmed and revalidated before being applied (`JodooConfig.java:215-227`).

| Entry point | Source | External overrides |
| :--- | :--- | :--- |
| `defaults()` | None | No |
| `fromEnvironment()` | None | Yes |
| `load(Path)` | Required UTF-8 file | Yes |
| `loadIfExists(Path)` | UTF-8 file if present, else defaults | Yes |
| `load(InputStream)` | UTF-8 stream | Yes |
| `fromProperties(Properties)` | In-memory properties | Yes |
| `plain(Properties)` | In-memory properties | No |
| `resolve(Properties, boolean[, Function<String,String>])` | Explicit source and override policy | Configurable; the third argument injects the environment lookup for deterministic tests |

`load(Path)` throws `IllegalArgumentException("config file not found: ...")` when the file is absent, avoiding silent fallback to defaults; `loadIfExists(Path)` is the explicit opt-in fallback (`JodooConfig.java:65-80`). The three-argument `resolve` overload accepts an injectable `Function<String,String>` environment lookup so precedence can be tested without mutating process environment variables (`JodooConfig.java:150-193`).

## 3. Key Reference

All 53 keys are emitted by `toProperties()` (`JodooConfig.java:102-135`) and enumerated in `JodooConfig.KEYS` (`JodooConfig.java:31-41`).

| Key | Default | Type | Purpose |
| :--- | :--- | :--- | :--- |
| `server.host` | `127.0.0.1` | string | Bind address |
| `server.port` | `0` | int | Bind port; `0` selects an ephemeral port |
| `server.maxConnections` | `256` | int | Fair connection permit |
| `server.maxRequests` | `32` | int | Fair in-flight request permit and dispatch pool size |
| `server.permitWaitMillis` | `5000` | long | Maximum wait for a request permit |
| `server.requestTimeoutMillis` | `120000` | long | Maximum wait for dispatch execution |
| `server.drainTimeoutMillis` | `10000` | long | Maximum wait during `stop()` |
| `server.maxBodyBytes` | `4194304` | int | Content-Length pre-check plus streamed read cap |
| `server.workers` | `clamp(4, 32, 2 × CPUs)` | int | Accept-pool thread count |
| `server.directDispatch` | `false` | boolean | Execute dispatch inline on accept workers (higher RPS, no soft request timeout) |
| `server.httpEnabled` | `true` | boolean | Enable the `http` worker role |
| `server.authMode` | `none` | enum (`none` \| `user`) | Require `SessionStore` cookies on web, JSON-RPC and admin routes |
| `server.sessionTimeoutMillis` | `1800000` | long | Session lifetime in milliseconds (minimum 1000) |
| `server.tlsEnabled` | `false` | boolean | Serve HTTPS with `HttpsServer` and a PKCS12 keystore |
| `server.tlsKeystore` | `` | string | PKCS12 keystore path (required when `tlsEnabled=true`) |
| `server.tlsKeystorePassword` | `` | string | PKCS12 keystore password |
| `server.apiTokensEnabled` | `false` | boolean | Opt-in R42 bearer-token authentication on `/jsonrpc` and `/admin` |
| `server.webhooksEnabled` | `false` | boolean | Opt-in R41 host composition of persisted endpoints, ORM/bus event sources and the `POST /webhook/<id>` route |
| `bus.enabled` | `false` | boolean | Enable `bus.bus`, `/longpolling/poll` and the RFC 6455 WebSocket listener |
| `bus.port` | `0` | int | WebSocket listener port; `0` selects an ephemeral port |
| `bus.maxConnections` | `64` | int | Concurrent WebSocket connection limit |
| `bus.maxFrameBytes` | `65536` | int | Maximum WebSocket frame payload size |
| `bus.pingIntervalMillis` | `30000` | long | WebSocket ping interval and stale-connection bound |
| `bus.longPollTimeoutMillis` | `30000` | long | Maximum `/longpolling/poll` wait |
| `server.dbName` | `` | string | Pin one database name (`^[a-z][a-z0-9_]{0,62}$`); single-db compatibility |
| `server.dbFilter` | `^.*$` | regex | Allow-list regex applied to visible database names (bounded, no lookarounds/backreferences) |
| `server.dbList` | `` | string | Comma-separated static database allow-list |
| `database.maxDatabases` | `16` | int | Maximum per-database runtime holders in one process |
| `server.filestoreDir` | `` | string | Opt-in SHA-1 content-addressed attachment filestore root (per-database shards) |
| `ai.enabled` | `false` | boolean | Enable the built-in agent runtime (no implicit network egress) |
| `ai.provider.endpoint` | `` | string | OpenAI-compatible `/chat/completions` URL (required when `ai.enabled=true`) |
| `ai.provider.model` | `` | string | Model identifier sent to the provider |
| `ai.provider.apiKey` | `` | string | Bearer token sent when non-blank |
| `ai.provider.timeoutMillis` | `30000` | long | Per-completion HTTP timeout |
| `ai.maxIterations` | `8` | int | Bounded agent loop iterations (1..64) |
| `worker.ownerId` | `worker-<UUID>` | string | Base lease owner identifier; pool members get `<ownerId>-<i>` |
| `worker.instances` | `2` | int | Number of `Worker` instances in the cron worker pool |
| `worker.maxWorkers` | `4` | int | Global job execution slots |
| `worker.maxPerKind` | `2` | int | Per-kind job execution slots |
| `worker.pollIntervalMillis` | `100` | int | Scheduler poll interval |
| `worker.leaseMillis` | `30000` | long | Lease duration before reaping |
| `worker.maxAttempts` | `3` | int | Attempts before dead-lettering |
| `worker.backoffBaseMillis` | `500` | long | Exponential backoff base |
| `worker.drainTimeoutMillis` | `10000` | long | Maximum wait for in-flight jobs on `stop()` |
| `worker.maxJobsPerPoll` | `16` | int | Claim cap per poll cycle |
| `worker.cronEnabled` | `true` | boolean | Whether `ir.cron` rows are enqueued |
| `worker.enabled` | `true` | boolean | Enable the `cron` worker role |
| `registry.syncEnabled` | `false` | boolean | Enable cross-worker registry generation synchronization |
| `registry.syncPollIntervalMillis` | `500` | int | Follower poll interval (`50..60000` ms) |
| `registry.nodeId` | `registry-<UUID>` | string | Publisher identity recorded in `jodoo.registry_log` |
| `registry.notifyMode` | `poll` | enum (`poll` \| `pg_notify`) | Cross-VM wakeup channel layered over the journal |
| `registry.notifyChannel` | `jodoo_registry` | string | PostgreSQL `LISTEN/NOTIFY` channel (`[a-z_][a-z0-9_]{0,62}`) |
| `registry.notifyPollMillis` | `100` | long | Listener drain interval (`10..5000` ms) |

The environment variable name for each key is `JODOO_` + the key uppercased with `.` replaced by `_` (for example `worker.cronEnabled` → `JODOO_WORKER_CRONENABLED`).

## 4. Validation and Error Semantics

- **Strict key set**: an unknown key in a properties source fails with `unknown <layer> config key: <key>` (`JodooConfig.java:218-230`).
- **Strict values**: a blank value fails with `blank <layer> config value for: <key>`; a malformed number fails with `invalid integer for <key>: <value>` or `invalid long for <key>: <value>`; a boolean accepts only `true`/`false` (case-insensitive) and otherwise fails with `invalid boolean for <key>: <value>` (`JodooConfig.java:232-259`).
- **Builder delegation**: range violations (for example `server.port=70000`, `worker.maxWorkers=0`, blank `worker.ownerId`, invalid `registry.notifyMode` / `registry.notifyChannel` / `registry.notifyPollMillis`) propagate directly from `ServerConfig.Builder.build()`, `WorkerConfig.Builder.build()` and `RegistrySyncConfig.Builder.build()` (`src/jodoo/core/config/RegistrySyncConfig.java`); setters never validate, so `build()` is the single validity gate (`docs/ARCHITECTURE.md` §6).
- **UTF-8 decoding**: files and streams are read through `InputStreamReader` / `Files.newBufferedReader` with `StandardCharsets.UTF_8`, not through the ISO-8859-1 legacy `Properties.load(InputStream)` byte path (`JodooConfig.java:67-70,80-83,128-131`).

## 5. Usage

Example `jodoo.properties` in the host working directory:

```properties
server.host = 0.0.0.0
server.port = 8069
server.maxRequests = 32
server.directDispatch = true
worker.instances = 4
worker.maxWorkers = 8
worker.cronEnabled = true
```

```java
JodooConfig cfg = JodooConfig.load(Path.of("jodoo.properties"));
RegistryManager mgr = RegistryPresets.withWorkerModels(Fixtures.baseModels());
MemoryStore store = new MemoryStore();
RpcServer rpc = new RpcServer(mgr, store);
WorkerSupervisor supervisor = new WorkerSupervisor(cfg, mgr, store, rpc);
supervisor.start();
```

`toProperties()` serializes the 50 effective values so a host can persist a resolved configuration; `JodooConfig.plain(cfg.toProperties())` reproduces it deterministically (`JodooConfig.java:102-135`).

### Startup script integration

`./run-server.sh` (`host/JodooServerMain.java`) loads `jodoo.properties` via `JodooConfig.loadIfExists(Path)` by default, or an explicit file via `--config <file>` / `--config=<file>` (`JodooConfig.load(Path)`, fails fast when absent). `--set <key=value>` / `--set=<key=value>` sets a `-D` system property before resolution, so it sits at the highest precedence layer; unknown keys are rejected against `JodooConfig.KEYS`. `--check` prints the effective 53 keys, active roles, generation, and model count without starting the server. `--no-compile` skips `javac`; `--store-dir <dir>` shares a pure-JDK file-backed `Store` across OS processes; `--jdbc-url` / `--jdbc-user` / `--jdbc-password` (or `JODOO_JDBC_URL` / `JODOO_JDBC_USER` / `JODOO_JDBC_PASSWORD`) compose a `JdbcStore` and, with `registry.notifyMode=pg_notify`, a PostgreSQL `LISTEN/NOTIFY` wakeup channel for multi-VM registry sync. Copy `jodoo.properties.example` to `jodoo.properties` for a ready-to-edit UTF-8 file (52 keys; `worker.ownerId` defaults to a generated UUID). `JODOO_POOL_TEST_ON_BORROW=true` restores the legacy per-borrow `Connection.isValid` probe; by default the JDBC pool relies on idle eviction and fatal SQLState eviction instead. When `--config <file>` is used (and roles are started), `host.JodooServerMain` attaches a `JodooConfig.Reloadable` to the HTTP server so request-level key edits take effect without restart. With `server.webhooksEnabled=true`, `host.WebhookComposition` requires `JODOO_WEBHOOK_SECRET_KEY` as the R35 masking key material (a startup secret outside the strict key schema), composes persisted `webhook.endpoint` channels and the ORM/bus event sources for the root runtime and each `DatabaseManager` view, and attaches the opt-in `/webhook/<id>` ingestor; startup fails closed when the key is absent. When the `ai` addon is installed, `host.AiProviderComposition` similarly registers the `ai.provider.secret` R35 masking key from `JODOO_AI_PROVIDER_SECRET_KEY` (outside the strict key schema, bounded to 256 characters) before the server starts, so stored `ai.provider.access_token` values are AES-GCM encrypted at rest and decrypted only for provider calls; without this variable protected token reads, writes and stored provider resolution fail closed. See [REGISTRY-SYNC.md](./REGISTRY-SYNC.md), [WEBHOOKS.md](./WEBHOOKS.md) and [AGENT-SKILLS.md](./AGENT-SKILLS.md).

## 6. Invariants and Boundaries

- **Package direction**: `jodoo.core.config` depends only on the immutable `ServerConfig`, `WorkerConfig`, and `RegistrySyncConfig` value objects; `jodoo.core.http` and `jodoo.core.worker` do not depend on `config`, so the dependency graph remains acyclic.
- **Safe hot reload**: `JodooConfig.Reloadable` watches a file-backed configuration using a SHA-256 content fingerprint, revalidates the full strict key set and value types, and atomically publishes a new immutable snapshot only on success; a failing parse or rejected structural change keeps the prior snapshot. Process-local defaults (`registry.nodeId`, `worker.ownerId`) remain stable across reloads, and environment / system-property overrides still win. `JodooServer.withReloadable` applies only request-level keys (`LIVE_RELOAD_KEYS`, e.g. `server.maxBodyBytes`, `server.requestTimeoutMillis`, `server.permitWaitMillis`, `server.drainTimeoutMillis`, `bus.longPollTimeoutMillis`, `ai.*`) on the next HTTP request; any change to ports, TLS, auth, pools, database or worker keys is rejected until restart.
- **TLS credential management**: `TlsCredentials` resolves `server.tlsKeystorePassword` inline, from `file:<path>` (first UTF-8 line), from `env:<VAR>` (uppercase allowlisted variable), or from `JODOO_TLS_KEYSTORE_PASSWORD` when blank. It eagerly validates a PKCS#12 keystore and at least one private key entry before `JodooServer` binds its HTTPS listener, and `describe()` never emits passwords. Secrets are masked in `ConfigCodec.mask` / `--check` output.
- **Single-process overrides**: environment and `-D` system properties are process-wide and apply to every `JodooConfig` resolution in that JVM that enables overrides.
- **Invariant compatibility**: does not violate the 22 core invariants in `AGENTS.md` §3 — no model class generation, no third-party dependencies, no direct `Store` access from the configuration layer, and no business models placed in `core`.

## 7. Verification and Code Index

| Artifact | Role |
| :--- | :--- |
| `src/jodoo/core/config/JodooConfig.java` | Loader, 53-key schema, precedence, strict validation, serialization |
| `src/jodoo/core/config/RegistrySyncConfig.java` | Immutable sync and notify settings with validated builder |
| `features/configuration.feature` | 16 Gherkin behavioral scenarios |
| `test/jodoo/core/bdd/ConfigurationBddTest.java` | 1:1 implementation of the 16 scenarios |
| `test/jodoo/core/config/ConfigTest.java` | 10 unit tests for key mapping, stream loading, trimming, overflow, external-layer errors, null arguments, round-trip |
| `docs/SERVER-AND-WORKER.md` | `ServerConfig` and `WorkerConfig` parameter semantics |
| `docs/REGISTRY-SYNC.md` | Cross-worker registry sync settings and multi-node deployment |

Full gate: `./run-tests.sh` → **462 PASS / 0 FAIL** (81 production classes, 22 `.feature` specifications, 51 registered test classes).
