# AI-Native Web Client Architecture

**Status**: Architecture design in progress — **implementation of Phase 1 is deferred pending the Phase 0 contract gate**. This document supersedes the earlier `AI-Native UI/UX Plan` framing (same file path, retained for stable references).
**Scope**: Stable interaction, context, capability, execution and workflow contracts that make AI a native capability of the Web Client, not an added module or dock.
**Related documents**: `docs/WEB-CLIENT-SPEC.md` (component/action/dataset/registry authority, `JWC-*`), `docs/WEB-DESIGN-SYSTEM.md` (visual authority), `docs/AGENTS.md` invariant 43, `docs/AGENT-SKILLS.md` (skill declarations), `docs/AGENT-HANDOFF-PAGE-SPEC.md` (`JAH-*` checkpoint contract), `docs/ROADMAP.md` R21/R46–R50/R54.

## 1. Review Outcome and Architectural Thesis

The architecture review conditionally approved the direction and **recommended against entering Phase 1 implementation directly**. The core finding: the earlier plan added AI UI on top of the existing Web Client instead of defining the contract between AI and the Web Client. Accumulating `ai_dock`, `ai.context_panel`, `ai.surface` and separate AI registries would couple every view to the Agent runtime.

Therefore this document defines **AI Interaction Contract** as the stable boundary between Web Client Surfaces and the AI Runtime. UI components never call `ai_agent_*` RPCs directly and never interpret Agent runtime state; they exchange typed interaction descriptors with a single coordinator.

The two-stack relationship is intentional:

```text
Web Client Specification (OWS / docs/WEB-CLIENT-SPEC.md)
  Defines Web Client architecture, components, extension mounts and contracts
      │
      ▼
AI-Native Web Client Architecture (this document)
  Defines AI Interaction, Context, Capability and Execution contracts
      │
      ▼
AI Runtime (AgentService / AgentSessionService / ToolRegistry)
  Executes Skills, Tools and durable Workflows on the caller's Env
```

Human developers and AI agents building on jodoo follow the same component, interaction, context and security contracts.

**Preserved from the original plan**: AI as a first-class capability, Skill-first entry, Global AI Dock as an initial surface, durable Session/Run, Human-in-the-loop, caller `Env` security boundary, staged delivery.
**Added by the review**: the Interaction Contract layer, three-way Context split, Draft State, Skill/Tool unification, Operation Execution Protocol, Session/Run state machine, verified Web Client extension API inventory, and a Phase 0 gate.

## 2. Logical Architecture

Five collaborating layers; these are logical responsibilities, **not** five new services or modules:

```text
User Interaction
  Web Client Surfaces (Global Dock, Record Panel, Inline Affordance, Checkpoint)
        │
        ▼
AI Interaction Layer
  Interaction Contract · Context Resolver · Skill Resolver · Interaction Coordinator
        │
        ▼
AI Runtime
  Session Service · Run Service · Agent Service · Tool Registry
        │
        ▼
Execution Governance
  Caller Env · Authorization · Operation Preview · Human Confirmation · Execution Receipt
        │
        ▼
Business Environment
  ORM / Business Models · ACL · Field Groups · Record Rules · Company Scope
```

`AI Interaction Surface` is a presentation concept only. A Surface collects user intent and renders contract results; it does not own Agent execution. Dock, Command Palette, Form, List, Kanban, Chatter, Field, Dialog, Dashboard and shop-floor workspaces are interchangeable Surfaces over the same Contract.

## 3. Current Baseline and Verified API Inventory

### 3.1 Verified today

| Area | Verified implementation |
| :--- | :--- |
| Agent JSON-RPC (`src/jodoo/core/web/MethodDispatcher.java`) | `ai_agent_run`, `ai_agent_inspect`, `ai_agent_session_start`, `ai_agent_session_advance`, `ai_agent_session_handoff`, `ai_agent_session_inspect`, `ai_agent_skill_list`, `ai_agent_skill_describe`, `ai_agent_skill_run` |
| Session semantics (`src/jodoo/core/agent/AgentSessionService.java`, `AgentService.java`) | `startSession` creates a `running` session and a `running` run; `advance` claims a lease and performs **one bounded step**; `handoff` accepts **only** `approve`, `revise`, `reject`, `migrate` on an owner-scoped session with `Neutralization.assertEgressAllowed`; `inspectSession` is read-only. Internal `pause` / `pauseForHuman` are Java methods, **not** RPCs. |
| Session states | `running`, `paused`, `awaiting_human`, and terminal `done`, `error`, `timeout`, `max_iterations`, `rejected`. `MAX_RESUME_COUNT = 32`, `MAX_CONTEXT_CHARS = 256_000`, `MAX_TIMEOUT_MILLIS = 120_000`. |
| Durable models | `ai.agent`, `ai.agent.skill`, `ai.provider`, `ai.agent.session`, `ai.agent.run`, `ai.agent.message`, `ai.agent.objective`, `ai.agent.dead_letter`, `ai.agent.reasoning` |
| UI surfaces | `addons/ai/static/src/js/ai_console.js` / `ai_console.css` / `ai_console.xml`: `ai.chatbox`, `ai.console`; QWeb templates `ai.AiChatbox`, `ai.AiComposer`, `ai.AiConversation`, `ai.AiBubble`, `ai.AiSessions`, `ai.AiConsole` |
| Component contract | AGENTS.md invariant 43 and `JWC-COMP-004`: `runtime.Component`, `static get template()`, external `t-name` QWeb, `[data-slot]` hosts, `Component.add(child, "slot")`, `patchHtml` slot preservation. `web.HtmlEditor` is a shared composed component. |
| Shell outlets (`addons/web/static/index.html`) | `data-shell-surface`: `chrome.navbar`, `chrome.user_menu`, `chrome.status_bar`, `chrome.app_switcher`, `chrome.control_panel`, `chrome.workspace`, `chrome.dialogs`, `chrome.command_palette`, `chrome.drawer` |
| Extension mounts | `JWC-SHELL-003` append/modify on stable identities; canonical categories in `JWC-VIEW-010`: `views`, `fields`, `view_widgets`, `actions`, `action_handlers`, `systray`, `services`, `formatters`, etc. `registry.category("systray")` is consumed by `web.NavBar`. |
| Checkpoints | R54 Handoff Pages (`docs/AGENT-HANDOFF-PAGE-SPEC.md`), bound-operator Page Sessions, grant-scoped operations, Read-only Receipt |
| Safety | `ai.enabled=false` default, R34 neutralization egress gate, invariant 22 no implicit elevation, strict CSP, escaped text |

### 3.2 Not verified / not existing — must be designed in Phase 0

| Previously assumed | Actual status | Required decision |
| :--- | :--- | :--- |
| `chrome.ai_dock` shell outlet | Does not exist | Add a declared `data-shell-surface` outlet, or reuse `chrome.drawer`, and test against `JWC-SHELL-003` |
| `registry.category("ai.context_provider")`, `ai.surface` | Do not exist | Prove existing `views` / `action_handlers` / `systray` / slot extension cannot satisfy the requirement before adding any AI-specific category |
| Cancel / Pause RPC mapped to `advance` / `handoff` | **Incorrect** — `advance` is a bounded step; `handoff` is a checkpoint decision | Define a state machine first, then decide which transitions need new runtime RPCs |
| `uid` in client context | Forbidden | Remove; principal comes from server `Env` |
| Operation preview and execution receipt models | Not defined | Define contract and map to existing models before adding any new model |

## 4. AI Interaction Contract

The Contract is the only interface through which Surfaces talk to the Runtime. It has five named responsibilities:

```text
AI Interaction
├── Interaction Contract        (typed intent, context, result, error)
├── Context Resolver            (assembles UI Context + Draft State; server validates)
├── Skill Resolver              (resolves user intent to an allowlisted Skill)
├── Execution Coordinator       (maps Interaction → Session / Run / Checkpoint / Receipt)
└── Surface Adapters            (Global Dock, Record Panel, Inline Affordance, Checkpoint)
```

**Contract invariants**

1. **C1 — Single entry point**: Surfaces submit `InteractionRequest` to the Coordinator; they do not call `ai_agent_session_*` RPCs, inspect `pending_tool_call`, or branch on runtime state names.
2. **C2 — Intent typing**: a request is either `skill` (declared skill id + bounded args), `prompt` (free-form, gated by `ai.enabled` and default agent), or `checkpoint_decision` (`approve|revise|reject|migrate` bound to a Session).
3. **C3 — Context separation**: a request carries `ui_context` and optional `draft_context`; the server builds `business_context` and `execution_context` from the caller's `Env`.
4. **C4 — Result typing**: a response is one of `answer`, `preview`, `checkpoint`, `receipt`, or `error`, with stable run/session identifiers and a bounded, escaped transcript summary.
5. **C5 — Surface neutrality**: no Contract field names a Surface, a DOM node, or a view type. Multiple Surfaces may observe the same Session (Decision 8).

Phase 0 must produce a concrete schema for `InteractionRequest` and `InteractionResult` plus a coordinator interface testable without mounting a Dock.

## 5. Context Architecture

Context is logically three layers. This is a logical split; it does not require three runtime objects.

```text
AI Interaction Context
├── UI Context          — where the user is operating
│   ├── App
│   ├── Action
│   ├── View
│   ├── Selection
│   └── Filters
├── Business Context    — what business object is involved and its state
│   ├── Primary Model
│   ├── Primary Records
│   ├── Related Business Objects
│   └── Contextual Data
└── Execution Context   — what this execution is allowed to do
    ├── Principal
    ├── Company Scope
    ├── Permissions
    ├── Generation
    └── Allowed Operations
```

### 5.1 Context Ownership (Decision 5)

- **Web Client supplies** `UI Context` from the active `ActionContainer` / `View` descriptor, never from URL strings or global DOM scraping. It also supplies an explicitly marked `Draft Context` (§5.2).
- **Server supplies and validates** `Business Context` by re-reading records through the caller's `Env`, and derives `Execution Context` from the authenticated session, ACL, field groups, record rules, R18 `allowed_company_ids`, and current generation.
- **Client claims are advisory only.** `uid`, `allowed_company_ids`, ACL grants and record-rule results are never accepted from the client as authorization input. **Client provides context; Server determines facts and permissions.**

```json
{
  "ui_context": {
    "app": "project",
    "action": { "id": 12, "model": "ir.actions.act_window" },
    "view": { "type": "form", "resModel": "project.task", "resIds": [42] },
    "selection": [42],
    "fields": ["name", "state", "deadline"],
    "filters": [],
    "generation": 17
  },
  "draft_context": {
    "record": { "resModel": "project.task", "resId": 42 },
    "modified_fields": { "partner_id": 7 },
    "changed_x2many": { "order_line": { "added": [91], "removed": [], "updated": [] } },
    "persisted": false
  }
}
```

`generation` is a UI consistency hint; the server resolves the live generation and rejects stale assumptions without elevating privileges. The logged-in uid is fixed (uid-switching is forbidden); `on_behalf_of_uid` on objectives remains a backend-governed property, never a client switch.

### 5.2 Persisted State vs Draft State (Decision 6)

An unsaved form can diverge from the database. Reading only persisted state can produce a confidently wrong analysis. Therefore `Record Context` has two distinct states:

```text
Record Context
├── Persisted State   — backend-authorized record data
└── Draft State       — client-side unsaved changes, explicitly marked persisted: false
```

Draft Context rules:

- Only fields currently accessible to the caller are included; unmodified fields are omitted from `modified_fields`.
- One2many / Many2many changes are expressed as explicit `added` / `removed` / `updated` sets, not as opaque blobs.
- Draft data is **never** treated as persisted fact. It is input to analysis and to Operation Preview only.
- Every server-side write re-reads the target record and re-validates state before execution (§9).

## 6. Skill and Tool Architecture

`AiSkillSpec` and `Agent Tool` are distinct abstractions and must not present two competing pickers to the user:

- **Skill**: a business-task entry point (e.g. `Analyze Sales Order`), declared and allowlisted.
- **Tool**: a concrete execution capability invoked by the Agent Runtime during a Skill (e.g. read order, read customer, analyze pricing).

```text
User Intent → Skill → Agent Runtime → Tool Registry → Odoo Env
```

1. The UI selects **Skills only**; Tools are never a primary user-facing entry.
2. The Agent Runtime owns Skill execution and Tool scheduling.
3. `ToolRegistry` owns tool registration, discovery, allowlist and permissions.
4. Each Skill declares a **Context Requirement** so inapplicable Skills are never shown:

```text
Skill: Analyze Sales Order
Context Requirements:
  model: sale.order
  cardinality: one
  required_fields: [partner_id, order_line, amount_total]
Capabilities: [read, analyze]
Side Effects: none
```

Skill declarations and `AiSkillSpec` remain governed by `docs/AGENT-SKILLS.md` and generation-scoped addon rules (R50).

## 7. Surface and Component Architecture

### 7.1 Surfaces over one Contract

Surface adapters translate between the Contract and a Web Client presentation. They are ordered by validation value, not by architectural centrality:

| Surface | Phase | Role |
| :--- | :--- | :--- |
| Global AI Dock | 1 | Model-independent entry via `#command-open` palette / gated systray item; overlays workspace without unmounting the active view |
| Record-Context Panel | 2 | Form / List contextual affordance, resolves Skills against the active model and Draft State |
| Inline AI Affordances | 3 | Field / row suggestion chips; read-only explanations first, writes only through §9 |
| Checkpoint Surface | 3 | `ai.AiCheckpointCard` + R54 Handoff Page link for bounded human decisions |
| AI Console | 4 polish | Administration plane (agents, skills, providers, sessions, runs, objectives, dead letters, reasoning); never mixed into the end-user dock |

### 7.2 Component boundaries

Follow invariant 43 and `JWC-COMP-004`: every AI UI unit is a first-class `runtime.Component` with an external `t-name` QWeb template and `static get template()`; composition uses `[data-slot]` hosts and `Component.add(child, "slot")`.

Divide components by **independent responsibility and state boundary**, not by visual element:

| Component | Decision | Responsibility |
| :--- | :--- | :--- |
| `ai.AiDock` | Keep | Surface container and layout orchestration |
| `ai.AiComposer` | Keep | User input and intent submission |
| `ai.AiTranscript` | Keep | Message presentation |
| `ai.AiSessionList` | Keep | Session selection and history |
| `ai.AiRunTimeline` | Keep | Run / tool-call status display |
| `ai.AiCheckpointCard` | Keep | Human authorization boundary |
| `ai.AiContextChip` | **Defer** | Render as a display element inside Dock / Transcript until a real reuse boundary appears |

Do not create components solely to satisfy invariant 43, and do not add `ai.context_provider` or `ai.surface` registry categories until the existing `JWC-SHELL-003` extension mount points, `data-slot` hosts and canonical categories are proven insufficient.

`addons/ai/static/src/xml/ai_console.xml` and `ai_console.js` migrate to composed templates declared in `addons/ai/manifest.toml` `[assets]`; `ai.console` and `ai.chatbox` remain available as client actions during migration. Reuse `web.HtmlEditor` for rich prompt drafting and `--glass-*` / `--radius-*` / `--shadow-lg` tokens from `docs/WEB-DESIGN-SYSTEM.md`.

## 8. Durable Workflow and State Model

### 8.1 Responsibility mapping

| Object | Responsibility | Current status |
| :--- | :--- | :--- |
| Interaction | One user intent at the Contract boundary | New logical concept; may map to a message or checkpoint without a new model |
| Session | Ongoing conversation and task context | `ai.agent.session` |
| Run | One concrete execution process | `ai.agent.run` |
| Message | User / Agent / Tool transcript entries | `ai.agent.message` |
| Checkpoint | Persisted boundary awaiting human decision | `awaiting_human` + `pending_tool_call` + R54 Handoff Page |
| Receipt | Proof of an executed operation and its result | R54 Read-only Receipt; extend for Contract executions |

**Do not add database models before checking whether existing models carry these responsibilities.**

### 8.2 Session state machine and RPC mapping

```text
running ──advance(step)──► running | awaiting_human | paused | done | error | timeout | max_iterations
awaiting_human ──handoff(approve|revise)──► running
awaiting_human ──handoff(reject)──► rejected (terminal)
paused ──(generation changed / resume)──► running
```

Verified semantics:

- `ai_agent_session_advance` performs **one bounded step** with a lease; it is not a Pause or Cancel control.
- `ai_agent_session_handoff` accepts `approve`, `revise`, `reject`, `migrate` and requires session ownership plus `Neutralization.assertEgressAllowed`; it is a checkpoint decision, not a general execution control.
- `pause` and `pauseForHuman` exist only as Java methods in `AgentSessionService`. There is **no Cancel or Pause RPC** today.

**Phase 0 must define the full transition table** (including Pause, Cancel, Retry, close-dock, refresh) and only then specify required RPC additions. Proposed lifecycle answers to be confirmed in Phase 0:

- Multiple Runs per Session: define whether `advance` continues one Run or opens a new Run on resume (`resume_count` is already tracked).
- Retry: create a new Run rather than mutating a terminal Run; preserve the failed Run for audit.
- Closing a Dock or refreshing the browser must **not** terminate a server-side Run; the Session is durable and Surface-independent (Decision 8).
- Multiple Surfaces may observe the same Session through `ai_agent_session_inspect`; only the bound owner may decide a checkpoint.

## 9. Security and Operation Execution Protocol

### 9.1 Existing boundaries (retained)

`ai.enabled=false` default; caller `Env` execution (invariant 22); ACL, field groups, record rules, R18 company scope; Handoff Grants; CSRF / Origin checks; `Idempotency-Key`; R34 neutralization egress gate; escaped, bounded model output; no raw HTML injection, no `safe_eval`; strict CSP with no inline styles; masked `ai.provider.access_token` (R35); isolated R54 Handoff Pages.

### 9.2 Operation Execution Protocol (Decision 7)

AI never calls a writing Tool without user authorization. All side-effecting operations follow one protocol that closes the TOCTOU gap between proposal and execution:

```text
Proposed Operation
    → Operation Preview
    → Human Confirmation
    → Server Revalidation
    → Authorization Check
    → Execution
    → Execution Receipt
```

**Preview** contains at minimum: target model, target record ids, target fields, proposed changes, expected record version / state, and required authority.

**Server Revalidation** re-reads the target records, checks ACL / field groups / record rules / company scope, and verifies the expected version or state. If state changed, the server rejects the operation and requires a fresh Preview.

**Four states must remain distinct**: AI suggestion, user confirmation, server authorization, and actual execution result. They are never collapsed into one boolean or one UI status.

This is compatible with R54 Handoff Page authorization: a Handoff Page can carry the Preview and collect the human Confirmation, while the Runtime performs Revalidation and records the Receipt.

## 10. Phased Delivery and Gates

**Implementation of Phase 1 is deferred until Phase 0 passes its gate.** Phase 0 is a contract and verification phase, not a UI implementation phase.

| Phase | Deliverables | Gate / acceptance |
| :--- | :--- | :--- |
| **Phase 0 — Architecture Contract** | AI Interaction Contract schema; three-layer Context Model; Draft State rules; Skill / Tool boundary; Interaction / Session / Run mapping and full state machine; Operation Execution Protocol and TOCTOU revalidation contract; verification of existing `Component`, `Chrome`, `Registry`, `data-shell-surface`, `JWC-SHELL-003` and Agent RPC capabilities | Written contract review; API verification report against `docs/WEB-CLIENT-SPEC.md` and `AgentSessionService`; explicit decision on any new RPC or shell outlet; **no Dock implementation before this gate** |
| **Phase 1 — Global AI Dock** | Dock Surface, Context Snapshot, Skill Discovery and read-only Skill Execution, Session / Message display, basic Run status feedback; add `data-shell-surface` outlet only if Phase 0 proves it necessary | `features/ai_native_ui.feature` + JS tests; `ai.enabled=false` and hostile-output tests; light/dark screenshots; `./run-tests.sh` green |
| **Phase 2 — Contextual Interaction** | Form / List Context integration, Draft State, contextual Skill resolution, contextual conversation, Session continuation; `ai.chatbox` migration to composed QWeb | Gherkin scenarios for context accuracy, ACL-filtered reads, draft vs persisted distinction, transcript escaping; browser screenshots on Home / Form / List |
| **Phase 3 — Controlled Actions** | Operation Preview, Human Confirmation, Server Revalidation, Inline Suggestions, R54 Handoff integration, Execution Receipt | TOCTOU / stale-state rejection tests, rollback and denial tests, checkpoint authority tests, zero silent writes |
| **Phase 4 — Platform Expansion** | Addon Surface Contributions, Dashboard / Kanban integration, accessibility, responsive layout, Console polish | Full JS/Java suite, 360/768/1280 px UAT, screenshot baseline update in `docs/WEB-DESIGN-SYSTEM.md` §9 |

Every implementation phase ships Gherkin scenarios, TDD red→green→refactor tests registered in `TestSuite.CLASSES`, an English Conventional Commit, and `./run-tests.sh` PASS with no external network call.

## 11. Decisions and Review Traceability

| ID | Decision | Resolution |
| :--- | :--- | :--- |
| D1 | Progress transport | Bounded polling on `ai_agent_session_inspect`; no new transport infrastructure |
| D2 | First Surface | Global Dock; model-independent, validates the Contract before per-view work |
| D3 | Inline suggestions | Read-only first; writes only through §9 |
| D4 | Localization | Source English, localized through `i18n` catalogs |
| D5 | Context Ownership | Client supplies UI Context + Draft State; server builds and validates Business + Execution Context |
| D6 | Draft State | Supported as an explicitly marked separate Draft Context |
| D7 | Operation Execution Protocol | No unauthorized write Tools; all side effects pass §9 |
| D8 | Cross-Surface Continuity | Sessions belong to durable Agent Interactions, not to a UI Surface |

Review items mapped to this document:

| Review item | Addressed in |
| :--- | :--- |
| 1 Overall architecture / five layers | §2, §4 |
| 2 Context Contract (UI/Business/Execution, Draft, no `uid`) | §5 |
| 3 Skill / Tool boundary and Context Requirements | §6 |
| 4 Dock is a Surface, not the architecture center | §4, §7.1 |
| 5 Premature componentization / unverified APIs | §3.2, §7.2 |
| 6 TOCTOU and Operation Execution Protocol | §9.2 |
| 7 Unified Session / Run state model and Cancel/Pause reality check | §3.1, §8 |
| 8 Delivery Plan reordering with Phase 0 | §10 |
| 9 Open Decisions D1–D8 | §11 |
| 10 AI-Native Web Client Architecture + OWS relationship | §1, §2 |
| 11 Conditional approval, implementation deferred | §1, §10 |

## 12. Visual Design Alignment

Implementation phases stay strictly under `docs/WEB-DESIGN-SYSTEM.md`: no new brand hue, token-only colors, frosted-glass overlays (`--glass-panel`, `--glass-border`, `--glass-blur`, `--shadow-lg`), pill controls, `surface-in .2s var(--ease)` with `prefers-reduced-motion: reduce`, offline allowlisted `fa-*` glyphs or the built-in default icon, and verified light/dark screenshots. Running, paused, awaiting-human, done and failed states use semantic tokens plus text labels, never color alone.
