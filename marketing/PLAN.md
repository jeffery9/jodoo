# jodoo Marketing Material Plan

**Scope**: planning only. Primary reader of the materials is an enterprise architect / CTO. This document also serves as the shared foundation for Forward Deployed Engineer (FDE) work in customer PoCs and technical evaluations: §7 defines what an FDE inherits, the on-site run path, and the gaps to close before deployment. It defines the message house, the material inventory, the evidence ledger, the release sequence, and the gates. Its message house is organized around the approved slogan in §3, and contains no marketing asset copy beyond that slogan and its approved alternate.

**Authority**: `AGENTS.md` (positioning, invariants, boundaries), `docs/README.md` §5 (authoring conventions), and the source tree are the only authorities for technical claims. Paths below are relative to the repository root `jodoo/`. Terminology follows the glossary in `AGENTS.md` and `docs/ARCHITECTURE.md` §0 (`ModelDef`, `Model`, `Registry`, `Env`, `Layer`, `Method`, `Call`, `Store`). An item in `docs/ROADMAP.md` marked Open or Partially addressed is a recommendation, never a capability.

---

## 1. SCQA framing

- **Situation**: business platforms are moving toward agent-driven callers, while the dominant ERP core synthesizes model classes through a Python metaclass and interprets expressions at runtime. The approved positioning line — `Write and run Odoo-style models in pure Java — faster, agent-ready.` — states the alternative in three testable clauses: pure-Java Odoo-style model execution, measured speed, and readiness for agent callers. jodoo composes declarative `ModelDef` contributions into generation-immutable `Registry` objects on a pure JDK 17 runtime with zero third-party dependencies (`README.md` §1, `AGENTS.md` §1, `docs/ROADMAP.md` §0 line 17).
- **Complication**: an architect cannot evaluate this from a feature list alone. The differentiator is structural — a machine-readable schema, ordered function layers, `Env`-owned transactions, identity-scoped ACL — while the product is a prototype with explicitly documented semantic boundaries and opt-in subsystems (`AGENTS.md` §5). Each slogan clause carries a condition: `pure Java` is not a Python translator, `faster` holds only under disclosed benchmark conditions, and `agent-ready` is an opt-in runtime plus a roadmap direction. Overstating maturity destroys credibility with this audience faster than understating features.
- **Question**: which verifiable facts answer "can I depend on this, where does it stop, and what does it cost to adopt?"
- **Answer**: lead with the business outcome the customer can name and the product's seat on the client business value stream, then resolve each slogan clause against the first-priority evidence quartet — parallel and concurrent execution, the built-in agent runtime, horizontal cross-node scale, and extreme performance as the AI-era argument — each backed by its evidence chain and its boundary in the same breath. Publish benchmark fairness conditions next to every multiple, and keep the AI-era *vision* labelled as direction while the agent and concurrency *mechanisms* are presented as implemented, opt-in code (`docs/ROADMAP.md` §0 lines 21–28, `AGENTS.md` §5 line 181).

**Narrative spine**: the client's business value stream is the headline — business change -> rule and model -> run and integrate -> verified outcome -> feedback. jodoo's value proposition is its seat on that stream: compress the distance, risk and cost between a changing business rule and a verified operational outcome, with **human users and first-class agent users** inside one identity, permission, durable session and transaction boundary; outside agents participate only by sending messages that jodoo routes to the appropriate internal agent user, never by directly operating jodoo tools. The product capability supply chain (capability definition -> generation publish -> callers -> business return) is the verifiable evidence layer behind that proposition, not the headline. P1 remains the priority order for assembling that evidence, not the order in which the story is told. Mechanisms are checkable detail behind an outcome, never the opening gesture.

**The one big insight**: the repository already contains proof for all four first-priority themes (51 Gherkin specifications, 14 mechanism documents, a repeatable Odoo 19 comparison, a one-off concurrency microbenchmark), but that proof is scattered across mechanism documents and the public-facing numbers have drifted out of sync with the code. Fact reconciliation plus a single P1 evidence pack is the highest-return action, ahead of any new general-purpose asset — provided the evidence pack is hung on the business value stream behind the value proposition, rather than presented as a technology showcase.

---

## 2. Audience contract

| Dimension | Decision |
| :--- | :--- |
| Persona | Architect / Manager (CTO, PM, principal engineer) |
| Decision criteria | Scalability, technical debt, integration surface, standards compliance, licence and exit cost |
| Narrative spine | Client business value stream first: business change -> rule and model -> run and integrate -> verified outcome -> feedback. The product's seat and value proposition lead; the capability supply chain and its checkable evidence follow; mechanism comes last |
| Narrative priority | **P1 (first priority)**: parallel / concurrent execution, built-in AI agent, horizontal cross-node scale, extreme performance and the AI-era argument. Everything else is P2 and follows P1. This is the priority of the evidence layer, not of the headline |
| Narrative style | Structural; "why" before "how"; bottom line up front |
| Density | High on architecture and evidence, low on superlatives; BLUF executive summary then layered detail |
| Emotional saturation | 5% for technical briefs, 40% for the pitch/positioning note |
| Visual language | Component hierarchies, layered architecture and deployment topology in plain ASCII (no Mermaid) |
| Slogan contract | `Write and run Odoo-style models in pure Java — faster, agent-ready.` organizes §3–§4; each of its three clauses must travel with its evidence row and its boundary qualifier |
| Forbidden | Roadmap items as shipped features, unqualified performance multiples, "production-ready", "drop-in Odoo replacement", "AI-native" without the roadmap qualifier, "distributed transactions", "agent enabled by default", mechanism names as headlines, technology-showcase openings, the buyer evaluation journey presented as the value stream, the internal technical pipeline presented as the headline, any slogan clause without its §3 qualifier |

**Terminology**: follows `docs/LAYER-MODEL-MEMO.md`, the single layer contract. One host Node (physical) runs many VMs; one VM runs many JVM processes; one JVM runs many database ENVs. ENV — the `DatabaseManager.Holder` per database — is the basic unit of distribution and horizontal scaling; `jodoo.core.orm.Env` is the transaction/request context inside it. `registry.nodeId` identifies a JVM-level sync node, not a host Node. "Cross-node" therefore means across ENVs/nodes, whether on virtual machines or physical hosts, including several JVMs on one host (`docs/REGISTRY-SYNC.md:98-109`). Convergence is `RegistrySync` over one shared `Store` with optional `pg_notify`; `RegistryJournal.publish` is serialized per JVM and cross-process atomicity is bounded by the `Store` backend (`AGENTS.md` §5 line 175).

Feature-to-benefit mapping is mandatory for every asset: each technical claim must state the architectural consequence, not just the mechanism.

---

## 3. Message house

**Primary slogan (organizing line)**: `Write and run Odoo-style models in pure Java — faster, agent-ready.`

| Slogan clause | What it asserts | Evidence | Boundary to state with it |
| :--- | :--- | :--- | :--- |
| Write and run Odoo-style models in pure Java | Declarative `ModelDef` contributions compose into generation-immutable `Registry` objects; no generated model classes, no Python interpreter, no per-model DDL | `README.md` §1, `docs/ARCHITECTURE.md` §1–§2, `src/jodoo/core/meta/Registry.java` | Odoo-style semantic compatibility, not a Python translator and not Odoo itself on the JVM; `ModelDef` / `Env` / layer terminology per §2 |
| faster | One-off microbenchmark and fair-DB Odoo 19 comparison | §4 benchmark rows, `docs/BENCHMARK.md`, `docs/CONCURRENCY-AND-SCALING.md` §4/§6 | Never quote a multiple without `synchronous_commit` settings, environment and the 2.28–3.67x equal-durable-commit range; HTTP transport ceiling; not a production commitment |
| agent-ready | Built-in opt-in agent runtime inside the same `Env`/ACL boundary, plus first-class agent user direction | §4 agent rows, `src/jodoo/core/agent/`, `features/agent_runtime.feature`, `docs/ROADMAP.md` §0 | `ai.enabled=false` by default; R46–R49 are Open roadmap direction, never default-on autonomous agents |

**Alternate approved positioning line**: `Odoo-style core, pure Java — measurably faster, agent-ready.` — `core` matches `README.md` §1 ("dynamic Odoo core") and avoids narrowing scope to ERP; use where the audience is architectural rather than developer-facing. Both replace `'write run odoo in java, faster and ai first'` without changing its three claims, and resolve their wording through the table above.

**Core statement (business headline)**: shorten the path from a changing business rule to a verified operational outcome — a pure JDK 17 substrate whose schema stays readable at runtime, whose human and first-class agent users share one `Env`, ACL and durable session boundary, and whose claims can be re-run rather than taken on trust (`README.md` §1, `docs/ROADMAP.md` §0 lines 21–28). The slogan is the technical expression of that outcome; the client business value stream stays the headline (§1).

The table below is the **evidence layer** of the product capability supply chain that backs the value proposition at each business value stream station, not the headline. P1 marks which evidence is assembled first; the six AI-era *pillars* remain a positioning direction, not a shipped guarantee, while the concurrency, agent and cross-node *mechanisms* are implemented and opt-in (`AGENTS.md` §5 line 181).

| Priority | Pillar | Verified mechanism | Architect benefit | Evidence |
| :--- | :--- | :--- | :--- | :--- |
| P1 | Parallel / concurrent execution | `ParallelMethods` explicit opt-in shard dispatch with an adaptive cost probe, writes kept on the calling thread's single transaction; `http`/`cron` roles, `WorkerSupervisor`, lock-free copy-on-write `MemoryStore`, bounded admission, optional `directDispatch` | Throughput without changing transaction ownership; bounded defaults instead of unbounded thread growth | `src/jodoo/core/orm/ParallelMethods.java`, `docs/CONCURRENCY-AND-SCALING.md` §1–§4, `features/concurrency_scaling.feature` |
| P1 | Built-in AI agent | LLM-agnostic `ModelProvider` / `OpenAiModelProvider` over pure-JDK `HttpClient`, nine built-in allowlisted `ToolRegistry` tools plus addon tools registered from the `Registry` generation's `AiContributions`, bounded `AgentLoop`, `AgentService` transcript through `Env`, generation-scoped agent skills with tool allowlists, composed system prompts and audited `skill` / `system_prompt` session fields, validated addon-owned `ai.agent` / `ai.agent.skill` management records, plus the `ai` addon's chatbox skill composer/transcript viewer and AI management console with agent/skill sections | Internally deployed agents act inside the same typed, identity-scoped, transactional boundary as the webclient; model output stays untrusted data, and outside callers do not operate jodoo tools directly | `src/jodoo/core/agent/`, `src/jodoo/core/meta/AiContributions.java`, `AiSkillSpec.java`, `AgentSkillService.java`, `addons/ai/`, `addons/ai/views/ai_views.xml`, `addons/ai/static/src/js/ai_console.js`, `AGENTS.md` §5 line 181, `features/agent_runtime.feature`, `features/agent_skills.feature`, `docs/ROADMAP.md` §0 pillar table |
| P1 | Horizontal / cross-node scale | `RegistrySync` + `RegistryJournal` + `DeclarativeModelDefCodec` over a shared `Store`, optional `pg_notify` wakeup, `DatabaseManager` multi-DB, durable `jodoo.job` queue with lease-epoch fencing | Nodes converge on one `Registry` generation; background work is shared and fenced across instances | `docs/REGISTRY-SYNC.md`, `docs/SERVER-AND-WORKER.md`, `AGENTS.md` §5 lines 172/175/180, `features/registry_sync.feature` |
| P1 | Extreme performance evidence | One-off microbenchmark: 20,980 RPS default dispatch, 21,367 RPS `directDispatch`, ~95,000 RPS in-process; fair-DB 8/8 operations at >=10x vs Odoo 19 | Concrete iteration budget for agent callers, with the transport ceiling and durability conditions disclosed | `docs/CONCURRENCY-AND-SCALING.md` §4/§6, `docs/BENCHMARK.md`, `docs/ROADMAP.md` §0 line 13 |
| P2 | Runtime determinism | Metadata composition, ordered `Method` layers, `Call.invokeSuper`, generation-pinned `Env`, `Expr` DSL / compiled `Domain` | No class generation, no Python interpreter, no `safe_eval`; schema evolution is an atomic generation publish | `README.md` §1, `docs/ARCHITECTURE.md` §1–§2, `docs/ROADMAP.md` §0 lines 30–39 |
| P2 | Transactional and identity integrity | `Env` undo log, `Store.Tx`, `rev`-guarded optimistic writes, three-layer `AclService` with `CallContext`, PBKDF2 sessions and opt-in TLS | Calls are atomic, rollback-safe and scoped to an authenticated identity; no implicit permission elevation | `AGENTS.md` §3 invariant 9/22, `AGENTS.md` §5 line 176, `docs/ACCESS-CONTROL.md` |

**AI architecture direction (Open, not shipped)**: external agents send messages into jodoo through allowlisted ingress (signed webhooks, API-token-authenticated message channels, inbound mail); jodoo routes each message to the appropriate internally deployed **agent user** (R47) — a first-class permission-bearing user with explicit identity, never a privileged daemon — who **holds objectives, is triggered by business events, and autonomously advances a durable session to a verifiable business outcome with delegated ACL intersection and human takeover (R49)**, reasons about business processes and rules with evidence pointers and dry-run change simulation (R48), and whose loop lives in a durable persisted session rather than a CPU process, surviving restarts, pausing/resuming and handing off to a human on failure (R46). No external tool-discovery or direct tool-invocation surface is planned; the `ai_tools_list` idea evaluated earlier is withdrawn. **Evidence-chain split**: only R21 (built-in agent runtime, opt-in via `ai.enabled=false`) is implemented; R46 durable session, R47 agent-user identity/routing (dedicated `res.users` principal), R48 rule reasoning, and R49 autonomous objectives are Open roadmap direction and must never be presented as shipped capabilities.

**Mandatory P1 disclosure**: `ai.enabled=false` and `bus.enabled=false` by default; `registry.syncEnabled=true` is opt-in and requires a shared `Store` and identical `baseDefs`, with snapshot-level merge (last-writer-wins) instead of a distributed transaction; `WorkerPool` instances are in-process threads, not OS processes; `MemoryStore` is not cross-row serializable; `directDispatch=true` disables soft request cancellation; `com.sun.net.httpserver` is the HTTP transport ceiling (`AGENTS.md` §5 lines 172/175/181–182, `docs/CONCURRENCY-AND-SCALING.md` §5). Other opt-in defaults: `server.authMode=none`, meta-model / IR / `res.*` families through `RegistryPresets` (`AGENTS.md` §5 lines 169–183).

---

## 4. Fact ledger and provenance

Every published number or capability claim resolves to a row here. If the row is unresolved, the claim does not ship.

**Slogan resolution**: `Write and run Odoo-style models in pure Java` resolves to the pure-JDK 17 / no-generated-classes and runtime-determinism rows; `faster` resolves to the fair-DB benchmark and one-off microbenchmark rows; `agent-ready` resolves to the opt-in agent runtime and AI-era pillar rows. No slogan clause introduces a claim absent from this table.

| Claim | Source | Status |
| :--- | :--- | :--- |
| Pure JDK 17, `java.*` + `com.sun.net.httpserver` only; no generated model classes, no per-model DDL | `README.md` §1, `AGENTS.md` §1, §3 invariant 1/5 | Verified |
| Current baseline: 1044 Java PASS / 161 JS PASS / 0 FAIL; 202 production sources under `src/` + 24 under `addons/`; 61 core + 12 addon-owned `.feature`; 117 core test Java sources + 14 addon-owned Java tests; 18 mechanism documents | `docs/ROADMAP.md` §0 line 11; corroborated by 61 files in `features/` and the `agent/`, `bus/`, `geo/`, `iiot/`, `message/` packages | Verified by document and file count; re-run `./run-tests.sh` at publication |
| Conflicting baseline: 598 Java / 51 JS / 101 classes / 25 `.feature` | `README.md:35`, `AGENTS.md:9`, `AGENTS.md:95`, `skills/jodoo-addon-dev-assistant/references/tdd-and-gates.md:12` | **Conflict — stale.** Prioritize current source state and `docs/ROADMAP.md` §0; reconcile all four locations before any publication |
| Older baseline: 462 PASS | `docs/SERVER-AND-WORKER.md:116`, `docs/CONFIGURATION.md:149`, `docs/REGISTRY-SYNC.md:140`, `docs/CONCURRENCY-AND-SCALING.md:106`, `docs/ACCESS-CONTROL.md:82` | **Conflict — stale.** Fix or footnote in the evaluation pack |
| Fair-DB benchmark: 8 of 8 operations at >=10x (11.90x–32.79x, geometric mean 15.70x), jodoo `synchronous_commit=off` vs Odoo 19 default `on`; equal durable commit caps single-row insert/delete at 2.28–3.67x while reads and batch writes reach 9–30x | `docs/ROADMAP.md` §0 line 13, `docs/BENCHMARK.md`, `scripts/bench_vs_odoo.py` | Verified **with conditions**; never quote a multiple without the durability setting and environment |
| One-off microbenchmark: 20,980 RPS default dispatch, 21,367 RPS `directDispatch`, ~95,000 RPS in-process; HTTP transport is the ceiling | `docs/CONCURRENCY-AND-SCALING.md` §4/§6 | Verified **with one-off microbenchmark qualification**; not a production commitment |
| Parallel method execution is explicit opt-in over disjoint shards; writes stay on the calling thread's transaction; adaptive cost-probe dispatch | `src/jodoo/core/orm/ParallelMethods.java`, `features/concurrency_scaling.feature` | Verified |
| Agent runtime is opt-in (`ai.enabled=false` by default): nine allowlisted tools, bounded loop, transcript through `Env`, model output untrusted | `AGENTS.md` §5 line 181, `src/jodoo/core/agent/`, `features/agent_runtime.feature` | Verified opt-in; never describe as default-on |
| ENV (`DatabaseManager.Holder`) is the unit of distribution and horizontal scaling; generation sync is today installed once per JVM on the top-level `RegistryManager`/`Store`, and non-pinned Holders pass `null` sync to their `RpcServer` | `docs/LAYER-MODEL-MEMO.md` §6, `host/JodooServerMain.java:182-183,265-266` | **Target model with verified implementation gap**; disclose before any scale claim |
| Cross-node sync resolves conflicts by snapshot merge, not a distributed transaction; `WorkerPool` is in-process threads | `AGENTS.md` §5 lines 172/175, `docs/REGISTRY-SYNC.md` | Verified boundaries; must accompany every scale claim |
| `jodoo-mem` 21.14x / 8-of-8 result | `docs/ROADMAP.md` §0 line 13 | Non-authoritative in-memory reference; exclude from marketing |
| Built-in agent runtime, realtime bus, multi-database / `dbfilter`, HTTP auth + TLS, geospatial, IIoT, mail chatter, flex fields, PDF/QWeb assets | `AGENTS.md` §5 lines 178–183, `docs/ROADMAP.md` §0 line 11 | Implemented but opt-in; state the enabling flag and the boundary |
| AI-era pillars (first-class agent users, business-rule reasoning and message ingress, identity/tenancy, transactional determinism, realtime fabric, shared UX, verifiable operations) | `docs/ROADMAP.md` §0 (AI-era positioning and architectural pillars) | **Positioning direction only**; label as roadmap, not capability |
| No Python translator; cross-model parent dot-path triggering pending; no QWeb/OWL runtime; `WorkerPool` is in-process threads; `com.sun.net.httpserver` is the HTTP ceiling | `AGENTS.md` §5 lines 161, 165, 172, 183; `docs/WEB-ADDON.md` | Verified boundaries; publish as risk FAQ |
| AGPL-3.0 for core and bundled addons; CLA with `git commit -s` for contributors | `README.md` §6, `LICENSE`, `CLA.md`, `CONTRIBUTING.md` | Verified; required in any adoption or procurement discussion |
| "No server-side onchange pipeline" vs R24 "server-side onchange, default_get and naming RPCs" | `AGENTS.md` §5 line 183 vs `docs/ROADMAP.md` line 97 | **Conflict — reconcile** against `src/jodoo/core/web/OnchangeService.java` and `RpcServer.java` before writing the RPC surface reference |

**Visual assets**: `jodoo-logo.png` (supplied approved Jodoo mark, 471×115 PNG, copied verbatim), `jodoo-logo.svg` (vector trace of that PNG, layered as `#0F1115` background, `#EFDED0` wordmark and `#BD6480` accent with `evenodd` counters), and `jodoo-logo-inverse.svg` (light-background variant: `#EFDED0` background, `#71639E` violet wordmark, `#BD6480` accent preserved). The earlier generated-design task was cancelled and its materials removed (`jodoo-logo-options.svg`, `DESIGN-PHILOSOPHY.md`, `jodoo-features.html`); these files are the only visual assets in `marketing/` and ship with the evaluation pack.

---

## 5. Material inventory (MECE by buyer question)

The material groups support one client business value stream; each asset must name the station it serves and the product's value proposition there before its mechanism:

```
CLIENT VALUE STREAM   business change -> rule & model -> run & integrate -> verified outcome -> feedback
                                        [ jodoo's seat: compress distance, risk, cost ]
CAPABILITY SUPPLY     write & run Odoo-style models (pure Java) -> generation publish
                      -> faster execution -> agent-ready callers -> business return
                      [ P1 evidence: performance, agent, cross-node, benchmark ]
```

The inventory below fixes the content.

Group A — **"What is this?"** (foundation, internal, prerequisite for all other assets)

| Asset | Form | Primary evidence | Gate |
| :--- | :--- | :--- | :--- |
| Message house + fact ledger | This plan, §3–§4 | `AGENTS.md`, `docs/ROADMAP.md` §0 | Conflicts resolved |
| Layer terminology contract | Deployment layer model and usage rules | `docs/LAYER-MODEL-MEMO.md` (registered in `docs/README.md` §2) | Used for every cross-node and ENV claim |

Group B — **"Is the architecture sound?"** (evaluation, external, CTO-facing)

**Priority**: the first three rows and the benchmark note are P1 and ship before the other Group B assets; the executive brief is rewritten to lead with the customer outcome, then these as evidence. The Group C deployment topology guide is their adoption-side companion. Each brief opens with the value it protects, not with the mechanism.

| Asset | Form | Primary evidence | Gate |
| :--- | :--- | :--- | :--- |
| Performance and concurrency brief (P1) | BLUF + ASCII shard/dispatch diagram, measured RPS with one-off qualification | `docs/CONCURRENCY-AND-SCALING.md` §1–§4, `src/jodoo/core/orm/ParallelMethods.java`, `features/concurrency_scaling.feature` | Transport ceiling and `directDispatch` trade-off stated |
| Agent runtime note (P1) | Tool surface, bounded loop, `Env`/ACL path, enabling flag | `src/jodoo/core/agent/`, `AGENTS.md` §5 line 181, `features/agent_runtime.feature` | `ai.enabled=false` default stated; vision labelled as roadmap |
| Cross-node scale brief (P1) | ASCII topology: nodes sharing one `Store`, `pg_notify`, generation convergence, queue fencing, explicit boundary box | `docs/REGISTRY-SYNC.md`, `docs/SERVER-AND-WORKER.md`, `AGENTS.md` §5 lines 172/175/180 | No distributed-transaction claim; in-process `WorkerPool` caveat |
| Benchmark and fairness note (P1) | Conditions, environment, trial data, durable-commit caveat | `docs/BENCHMARK.md`, `scripts/bench_vs_odoo.py` | No unconditioned multiple |
| Two-page executive brief | BLUF + ASCII component hierarchy, value-stream-first with P1 evidence | `README.md` §1–§4, `docs/ARCHITECTURE.md` | No roadmap item presented as shipped |
| Architecture brief | Layered ASCII diagram: metadata / method layers / ORM / runtime / sync; feature-to-benefit table | `docs/ARCHITECTURE.md`, `docs/ORM-SEMANTICS.md`, `docs/META-MODEL.md` | Terminology per `docs/README.md` §5.3 |
| Boundaries and risk FAQ | "Where does it stop" + licence/CLA answer | `AGENTS.md` §5, `LICENSE`, `CLA.md` | Every boundary stated with its opt-in flag |

Group C — **"Can my team adopt it?"** (adoption, technical, depends on Group B)

| Asset | Form | Primary evidence | Gate |
| :--- | :--- | :--- | :--- |
| Quickstart | Commands and first `ModelDef`/`Env` example | `README.md` §2, `run-server.sh`, `run-tests.sh` | Commands verified against current scripts |
| Deployment topology guide | ASCII node diagram: shared `Store`, `pg_notify`, multi-DB, roles, TLS | `docs/REGISTRY-SYNC.md`, `docs/CONCURRENCY-AND-SCALING.md`, `AGENTS.md` §5 line 180 | Opt-in defaults explicit |
| Addon and RPC surface reference | Route/protocol list with enabling flags | `docs/PROJECT-ADDON.md`, `docs/WEB-ADDON.md`, `src/jodoo/core/http/RpcServer.java` | onchange conflict resolved |
| Addon AI extension contract | Reference for the implemented SPI: `AddonCode.aiTools()` / `aiProviders()` / `aiRoles()` / `aiSkills()`, generation-scoped `AiContributions` published with `Registry`, built-in/addon tool name-collision rejection, validated addon-owned `ai.agent` / `ai.agent.skill` management models with ACLs, `AgentSkillService` / `AgentRoleService` runtime resolution with allowlist restriction and audited `skill` / `system_prompt`, and the `ai` addon's views, chatbox (`ai.chatbox`) and management console (`ai.console`) client components | `src/jodoo/core/meta/AiContributions.java`, `AiToolSpec.java`, `AiProviderSpec.java`, `AiSkillSpec.java`, `src/jodoo/core/agent/ToolRegistry.java`, `AgentService.java`, `AgentSkillService.java`, `src/jodoo/core/module/AddonCode.java`, `addons/ai/` (`views/ai_views.xml`, `static/src/js/ai_console.js`), `features/agent_runtime.feature`, `features/agent_skills.feature`, `addons/ai/tests/features/ai_console.feature`, `docs/AGENT-SKILLS.md` | Implemented (current implementation); caller `Env`/ACL, `ai.enabled` fail-fast and neutralisation disclosed; agent run lifecycle hooks remain a gap |

Group D — **"Where do I encounter it?"** (distribution, last, reuses B and C)

| Asset | Form | Primary evidence | Gate |
| :--- | :--- | :--- | :--- |
| README rewrite (first 40 lines) | Positioning, verified baseline, quickstart link, boundaries link | §4 fact ledger | `./run-tests.sh` PASS recorded |
| Release announcement | Short technical announcement to developer/architect channels | Group B brief | Links to benchmark note and risk FAQ |

---

## 6. Release sequence

```
Phase 0  FACT INTEGRITY
         run-tests.sh | reconcile 598/462/831 baselines | resolve onchange conflict
         v
Phase 1  FOUNDATION      message house + fact ledger
         |
         v
Phase 2  EVALUATION      [P1] performance/concurrency brief, agent runtime note,
         |               cross-node scale brief, benchmark note
         |               [P2] executive brief -> architecture brief -> risk FAQ
         v
Phase 3  ADOPTION        quickstart -> [P1] deployment topology -> addon/RPC reference
         |
         v
Phase 4  DISTRIBUTION    README rewrite -> announcement
```

Dependent work stays sequential: no distribution asset ships before the fact ledger and the risk FAQ are stable, and P1 assets ship before P2 assets inside a phase. Independent P1 assets can be produced in parallel. Phase names describe the production sequence of assets, not stations of the client business value stream.

---

## 7. FDE foundation layer (customer PoC / technical evaluation)

The FDE uses this plan as the single source of truth. No customer-facing claim is invented on site: every statement resolves to a §4 ledger row, and every boundary comes from `AGENTS.md` §5. The FDE's job in a PoC is to make the architecture observable, not to argue maturity.

### 7.1 What an FDE inherits

| PoC need | Reusable asset | Source path | On-site use |
| :--- | :--- | :--- | :--- |
| Verified claim set | Message house and fact ledger | §3–§4 of this plan, `README.md` §1–§4, `AGENTS.md` §3 | Answer architecture questions without improvising numbers |
| Green gate before any demo | Full test entry point (`--filter`, `--list`, `--stack`, `--quiet --json`) plus JS tests | `run-tests.sh`, `run-js-tests.sh`, `README.md` §2 | Open the engagement with a reproducible PASS |
| Runnable evaluation instance | Host launcher with `--check`, `--config`, `--set`, `--store-dir`, `--jdbc-url`, `--no-compile` | `run-server.sh`, `host/JodooServerMain.java`, `jodoo.properties.example` | Print effective config, then stand up a single node or a shared-store node |
| Live probe surface | `/health`, `/health/live`, `/health/ready`, `/jsonrpc`, `/admin`, `/web`, `/web/dataset/*` | `README.md` §2, `src/jodoo/core/http/RpcServer.java`, `src/jodoo/core/web/WebApp.java` | Smoke-check the instance in front of the customer |
| Worked addon example | Odoo-layout `project` project management and service resource addon: manifest, models, controllers, views, security, i18n, board component | `addons/project/`, `docs/PROJECT-ADDON.md` | Show a real model, method layer, controller and view without building one from zero |
| Customer-specific extension | Addon scaffold and static verifier | `skills/jodoo-addon-dev-assistant/scripts/scaffold_addon.sh`, `verify_addon.sh`, `SKILL.md` §Scripts | Build the evaluation model in the same layout; `verify_addon.sh` is static checking, not a substitute for `./run-tests.sh` |
| Fair comparison | Repeatable Odoo 19 benchmark with disclosed conditions | `scripts/bench_vs_odoo.py`, `docs/BENCHMARK.md`, `docs/ROADMAP.md` §0 line 13 | Run only with `synchronous_commit` and environment stated; destroy temporary containers, networks and volumes after the trial |
| Honest limits | Boundaries and risk FAQ, licence note | `AGENTS.md` §5, `LICENSE`, `CLA.md`, Group B of §5 | Answer "where does it stop" and "what does adoption cost" |

### 7.2 On-site run path

```
0  GREEN GATE     run-tests.sh (Java + JS) ; resolve §4 conflicts first
   |
1  STAND UP       run-server.sh --check -> --config/--set -> /health probes
   |
2  PROVE          /jsonrpc + /web/dataset/* + addons/project demo
   |              cross-check against features/*.feature
   v
3  EXTEND         scaffold_addon.sh -> ModelDef / Method layers
   |              -> verify_addon.sh -> run-tests.sh
   v
4  DISCLOSE       boundaries FAQ + benchmark fairness note + AGPL/CLA note
```

Step 2 is where the customer is won: name the outcome first, then show observable behaviour tied to `features/*.feature`, not mechanism slides. Step 4 is mandatory even when the customer does not ask.

**P1 demo order** (priority of the evidence layer; each item is shown as checkable evidence for a business value stream station, not as a technology tour): (1) parallel / concurrent path — `ParallelMethods` adaptive shard dispatch under a bounded harness, with the one-off RPS qualification and the transaction-ownership rule; (2) built-in agent — enable `ai.enabled`, run an allowlisted `ToolRegistry` call on the caller's `Env`, disclose the `ai.enabled=false` default; (3) cross-node — two nodes on separate virtual or physical hosts sharing one `Store`, publish a `Registry` generation and show convergence via `pg_notify` or `/admin registry_sync_now`; (4) performance and AI-era wrap-up from the benchmark note with conditions. Every step shows its enabling flag and its §3 boundary, and no step claims distributed transactions.

### 7.3 Gaps to close before FDE deployment

| Gap | Why it blocks the PoC | Closing artifact |
| :--- | :--- | :--- |
| Conflicting baselines across `README.md`, `AGENTS.md` and five mechanism docs | A customer who checks the repo sees inconsistent numbers | Phase 0 reconciliation |
| onchange conflict (`AGENTS.md` §5 line 183 vs `docs/ROADMAP.md` line 97) | Ambiguity while demonstrating the RPC surface | Group C addon/RPC surface reference |
| No single PoC runbook encoding §7.2 | Each FDE improvises the sequence and skips disclosure | New Group C asset: PoC runbook (planning only) |
| No disclosure-ready limits/licence one-pager | Trust risk when opt-in defaults surface mid-demo | Group B boundaries and risk FAQ |
| Evaluation instance starts from an empty store | Time lost before the first meaningful `Env` transaction | Group C quickstart extension with example data from `addons/project/data/` |
| Opt-in defaults not obvious (`server.authMode=none`, `ai.enabled=false`, `bus.enabled=false`, `RegistryPresets`) | A demo can silently overstate the shipped surface | Group B architecture brief + PoC runbook |

### 7.4 FDE guardrails

- Never demo an Open or Partially addressed roadmap item as shipped; the six AI-era pillars stay labelled as `docs/ROADMAP.md` §0 positioning.
- Show the enabling flag for every opt-in capability during the demo, including authentication, TLS, agent runtime, bus, meta-model, IR and `res.*`.
- Quote performance only with its fairness conditions; remove temporary Docker resources created for the comparison.
- Re-run `./run-tests.sh` on the day of the evaluation and use that day's numbers, not a cached figure.
- Any new customer claim discovered on site goes back into the §4 ledger before it is reused.

---

## 8. Red-team objections

The first three technical objections map one-to-one to the slogan clauses: "Is it Odoo-compatible?" to `pure Java`, "10x is a benchmark trick." to `faster`, and "AI-agent support is vapour." to `agent-ready`.

| Objection | Required response in the materials |
| :--- | :--- |
| "This is a prototype, not a platform." | State the prototype framing from `README.md` §1, then show the verification scale (51 specifications, baseline PASS, 14 mechanism documents). Do not argue production readiness. |
| "AGPL-3.0 is a procurement blocker." | Put licence, CLA and `git commit -s` in the risk FAQ; no euphemism. |
| "Is it Odoo-compatible?" | Describe semantic parity mechanism-by-mechanism and list §5 boundaries; never claim drop-in replacement or Python execution. |
| "10x is a benchmark trick." | Publish `synchronous_commit` settings, PostgreSQL 16 environment, trial data, and the 2.28–3.67x durable-commit range in the same breath as the headline. |
| "AI-agent support is vapour." | Label the six pillars as `docs/ROADMAP.md` §0 positioning; describe only opt-in, currently implemented surfaces (`ai.enabled`, `ToolRegistry`, `AgentLoop`, `bus.enabled`) with their defaults. |
| "Cross-node means distributed transactions and OS-process workers." | State the boundary: `registry.syncEnabled=true` requires a shared `Store` and identical `baseDefs`, conflict resolution is snapshot merge rather than a distributed transaction, `WorkerPool` is in-process threads, and `RegistryJournal.publish` is serialized per JVM (`AGENTS.md` §5 lines 172/175). |
| "Parallel execution breaks my transaction model." | Explain that `ParallelMethods` is explicit opt-in over disjoint shards with adaptive dispatch and that every write stays on the calling thread's single transaction (`src/jodoo/core/orm/ParallelMethods.java`). |
| "Zero dependencies means reinvented, unproven infrastructure." | Point to `com.sun.net.httpserver` ceiling, in-process `WorkerPool`, and `MemoryStore` non-serializable transactions in `AGENTS.md` §5 line 172 as honest limits. |

---

## 9. Quality gate

An asset ships only if all checks pass:

1. **Fact check**: every number and capability resolves to a §4 ledger row and to at least three distinct sources across the asset set (`README.md`, `AGENTS.md`, `docs/` mechanism documents or `src/`).
2. **Conflict handling**: contradictions are stated explicitly, with the current source state given priority (`references/citation_ethics.md` §3).
3. **Structure**: SCQA or BLUF framing, MECE grouping, clear hierarchy, feature mapped to benefit.
4. **Audience fit**: architect persona density, 5%/40% emotional saturation by asset type, ASCII-only diagrams, no Mermaid.
5. **Integrity**: no Open/Partially addressed roadmap item written as verified; opt-in flags and known boundaries present; benchmark conditions preserved.
6. **Style**: no vague hedging, tricolon padding, hollow superlatives, or stock transitions; lead with value rather than mechanism.
7. **Conventions**: English only, repo-root-relative paths with line numbers for evidence, glossary terms exact, `./run-tests.sh` PASS after any production change (`docs/README.md` §5).
8. **FDE readiness**: the assets an FDE needs for §7.2 steps 0–4 exist, opt-in flags are shown, and the §7.3 gaps are closed or explicitly accepted before an on-site evaluation.
9. **P1 coverage**: every P1 theme (parallel/concurrent execution, built-in agent, cross-node scale, extreme performance / AI-era) has a verified mechanism, at least one evidence path, and its boundary in the asset; P1 assets are complete before P2 assets in the same phase.
10. **Value stream primacy**: the asset states its station on the client business value stream, the product's value proposition at that station and one customer-nameable outcome before any mechanism; capability supply chain and P1 facts appear only as checkable evidence behind that outcome; the buyer evaluation journey and the internal technical pipeline are never presented as the value stream; layer claims follow `docs/LAYER-MODEL-MEMO.md`.
11. **Slogan integrity**: every use of `Write and run Odoo-style models in pure Java — faster, agent-ready.` (or its alternate line) carries the §3 clause qualifiers: pure Java is not a Python translator, `faster` ships with benchmark conditions, and `agent-ready` is opt-in plus roadmap direction.

---

## 10. Sources

Direct evidence (code, specifications, scripts): `src/jodoo/core/` (notably `meta/Registry.java`, `meta/RegistryManager.java`, `orm/Env.java`, `orm/ParallelMethods.java`, `http/RpcServer.java`, `web/OnchangeService.java`, `web/WebApp.java`, `agent/`, `bus/`), `features/*.feature`, `test/jodoo/core/`, `scripts/bench_vs_odoo.py`, `run-tests.sh`, `run-js-tests.sh`, `run-server.sh`, `host/JodooServerMain.java`, `jodoo.properties.example`, `addons/project/`, `skills/jodoo-addon-dev-assistant/scripts/`, `LICENSE`, `CLA.md`.

Supportive evidence (documents): `README.md`, `AGENTS.md` §1/§3/§5, `docs/README.md` §2/§5, `docs/ARCHITECTURE.md`, `docs/ORM-SEMANTICS.md`, `docs/META-MODEL.md`, `docs/ACCESS-CONTROL.md`, `docs/SERVER-AND-WORKER.md`, `docs/CONCURRENCY-AND-SCALING.md`, `docs/REGISTRY-SYNC.md`, `docs/WEB-ADDON.md`, `docs/PROJECT-ADDON.md`, `docs/BENCHMARK.md`, `docs/ROADMAP.md` §0, `docs/LAYER-MODEL-MEMO.md`, `skills/jodoo-addon-dev-assistant/SKILL.md` §Scripts, `CONTRIBUTING.md`.
