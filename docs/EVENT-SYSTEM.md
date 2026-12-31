# Event System — Architecture and Design

**Status**: Planning and design document (no implementation yet)
**Scope**: A declarative event orchestration system built on `base.automation`, `ir.cron`, `ir.actions.server` and `MessageService`: `event.rule` defines condition, recipients, templates, optional AI analysis and human approval; `event.log` records durable delivery evidence; §11 adds multi-stage `event.orchestration` / `event.run` so one business event can be managed across ordered, observable, recoverable steps with notification as one stage. In this document `event.*` denotes the orchestration plane, not Odoo's `event.event` attendance application.
**Related documents**: `docs/ROADMAP.md` (proposed R56), `docs/AI-NATIVE-UI-UX.md` (Interaction Contract, Operation Execution Protocol), `docs/WEB-CLIENT-SPEC.md` (`JWC-COMP-004`, `JWC-SHELL-003`, `JWC-VIEW-010`), `docs/WEB-DESIGN-SYSTEM.md`, `docs/MODULE-LIFECYCLE.md`, `docs/AGENT-HANDOFF-PAGE-SPEC.md` (checkpoint and two-phase external I/O precedent), `docs/AGENT-SKILLS.md`, `AGENTS.md` invariants 9, 22, 43.

## 1. Problem and Goal

Today the three building blocks exist but are not composed:

| Primitive | Current capability | Gap |
| :--- | :--- | :--- |
| `base.automation` (`src/jodoo/core/ir/AutomationService.java`, R29) | `on_create` / `on_write` / `on_unlink` rules with `trigger_field_ids`, bounded reentry depth 5, invoking `ir.actions.server` on caller `Env` | No `on_time` trigger; no condition evaluation beyond trigger/field match; no recipient or channel semantics |
| `ir.cron` (`src/jodoo/core/worker/WorkerDefs.java`, `JobQueue.java`) | Due-job discovery by `nextcall`, `interval_type` / `interval_number`, `numbercall`, `doall`, lease-based execution via `ir.actions.server` | No declarative condition or notification payload |
| `MessageService` (`src/jodoo/core/message/MessageService.java`, R33) | Channel-neutral `MessageEnvelope`, `SmtpEmailChannel`, `MailboxEmailChannel`, `HttpGatewayChannel` (`sms`, `webhook`, `push`, `chat`), independent `DeliveryReceipt`, bounded retries, `idempotencyKey` dedup, `Neutralization` egress gate | No rule definition, no recipient resolution, no in-app channel, no durable per-delivery audit model |

A business user who wants "when a task is overdue, notify the responsible user in-app and by email, at most once per day" must currently hand-wire an automation rule, a server action, Java code, channel ids and an ad-hoc log.

**Goal**: one declarative `event.rule` that composes those primitives without duplicating any of them, plus `event.log` for durable delivery evidence and standard Web Client views for event rule configuration and delivery history. For events that need more than one send or a staged lifecycle, §11 adds an explicit orchestration control plane over the same primitives so multi-step, multi-stage handling has one run instance, one state machine and one operator control surface instead of scattered automation rules; notification is one stage of that lifecycle.

## 2. Model Choice: `event.rule` + `event.log` (+ opt-in `event.orchestration`) vs a Generic Persisted `event` Model

| Option | Verdict | Reason |
| :--- | :--- | :--- |
| **A. `event.rule` + `event.log`** | **Recommended** | Adds only the two concepts actually missing: declarative rule definition and durable delivery audit. Triggering is already `base.automation` / `ir.cron`; transport is already `MessageService`. |
| B. Generic persisted `event` / `event.log` bus | Rejected for this scope | `base.automation` already is the event trigger engine and `ir.cron` the scheduler. A second generic event bus would duplicate dispatch, reentry control and lease semantics, and still need a rule/subscription model to answer "who gets notified when". |
| C. Pure `base.automation` + `ir.actions.server` | Rejected | Cannot express condition domains, recipient strategy, template, channel policy, dedup window or a queryable delivery history without a persisted rule and log. |

**Design decision**: adopt Option A, upgraded to the Event System naming: `event.rule` + `event.log` form the single-stage core, and §11 adds opt-in `event.orchestration` / `event.run` models for multi-stage lifecycle control. A normalized `BusinessEvent` Java record (not a persisted `event` model) carries the trigger payload between the source and `EventService`. For AI participation, reuse R49 `AgentObjectiveService` / `AgentSessionService` / `AiSkillSpec` rather than adding an `event` or AI-specific queue model. If a future cross-module event bus is needed, `BusinessEvent` can be backed by it without changing `event.rule`, `event.log` or `event.orchestration`.

## 3. Logical Architecture

```text
Trigger Sources
  base.automation (event) --> ir.actions.server (state = event_evaluate)
  ir.cron (schedule)      --> ir.actions.server (state = event_evaluate)
                                     |
                                     v
                        EventService.evaluate(Env, BusinessEvent)
                          |
                          +-- 1. Load active event.rule for model + trigger
                          +-- 2. Evaluate domain against caller Env (ACL / rules / company)
                          +-- 3. Resolve recipients (users / record field / email field)
                          +-- 4. [Optional] AI Orchestration Stage
                          |      delegatedEnv -> AiSkillSpec -> AgentSessionService
                          |      analysis / proposal / checkpoint
                          +-- 5. [Optional] Human Approval (R54 Handoff Page)
                          +-- 6. Render subject + body (bounded placeholder substitution)
                          +-- 7. Dedup / suppression check (idempotency key)
                          +-- 8. Reserve event.log rows (state = pending)
                          +-- 9. Dispatch via MessageService.send(env, envelope, channelIds)
                                     |
                        +------------+------------+---------------+
                        v            v                            v
                   In-app channel  Email channels          HTTP gateway channels
                   (bus /          SmtpEmailChannel         HttpGatewayChannel
                    message_center / MailboxEmailChannel     (sms, webhook, push, chat)
                    chatter)
                        |
                        v
                  event.log receipt rows (sent / failed / suppressed / awaiting_human)
```

**Composition contract**: every `event.rule` owns one `ir.actions.server` record (`state = event_evaluate`, `event_rule_id` reference). Event mode creates a `base.automation` rule pointing at that server action; cron mode creates/links an `ir.cron` row pointing at that server action. The same `EventService.evaluate` entry point handles both. When `agent_mode != none`, that same evaluation invokes a declared `AiSkillSpec` through `AgentService` / `AgentSessionService` on `AgentRoleService.delegatedEnv`. No new scheduler, automation engine, AI queue, or HTTP/SMS/email driver.

**AI is not a `MessageChannel`**: channels are transport drivers with egress authority; an agent is a reasoning participant whose untrusted text output is escaped and passed through the same `MessageService` egress gate as any template text.

§11 extends this architecture upward, not sideways: `EventService.evaluate` remains the single entry for both triggers, and optionally starts or wakes one `event.run` whose steps call `event.rule` / `MessageService` rather than owning a separate scheduler, transport or agent runtime.

## 4. Data Models

### 4.1 `event.rule`

| Field | Type | Purpose |
| :--- | :--- | :--- |
| `name` | char, required | Rule label shown in list/form and logs |
| `active` | boolean, default true | Archive without deleting history |
| `model_id` | many2one `ir.model`, required | Target model |
| `trigger_mode` | selection `event \| cron`, required | Which underlying primitive fires the rule |
| `event_trigger` | selection `on_create \| on_write \| on_unlink` | Used when `trigger_mode = event`; mirrors `base.automation` |
| `trigger_field_ids` | text | Watched field names for `on_write`; mirrors `base.automation.trigger_field_ids` |
| `cron_id` | many2one `ir.cron` | Used when `trigger_mode = cron` |
| `action_id` | many2one `ir.actions.server` | The composed execution unit |
| `domain` | text, default `"[]"` | Odoo domain literal compiled and evaluated on caller `Env` |
| `recipient_source` | selection `users \| record_field \| email_field` | How recipients are resolved |
| `recipient_user_ids` | many2many `res.users` | Explicit users for `users` |
| `recipient_field` | char | Dot-path on the record for `record_field` / `email_field` |
| `channels` | text | Comma-separated allowlisted `MessageService` channel ids; `in_app` is a reserved pseudo-channel |
| `in_app_target` | selection `message_center \| chatter \| bus` | Destination for `in_app` |
| `subject_template` | char | Plain-text subject with `{{field}}` placeholders |
| `body_template` | text | Plain-text body with `{{field}}` placeholders |
| `dedup_minutes` | integer, default 0 | Suppression window keyed by `(rule, record, channel)` |
| `agent_mode` | selection `none \| enrich \| decide`, default `none` | Optional AI orchestration: `enrich` produces a bounded analysis summary; `decide` additionally proposes recipients/channels subject to approval |
| `agent_role` | char | Declared agent role name from `AgentRoleService` |
| `agent_skill` | char | Allowlisted `AiSkillSpec` name (Skill-first entry; no Tool picker) |
| `agent_prompt_template` | text | Plain-text prompt with `{{field}}` placeholders; no dynamic evaluation |
| `agent_max_iterations` | integer, default 4 | Bounded agent step budget |
| `agent_max_wall_millis` | long, default 30_000 | Bounded wall-clock budget |
| `approval_policy` | selection `none \| human_on_egress`, default `none` | Requires R54 Handoff Page approval before send; mandatory when `agent_mode = decide` |
| `on_agent_failure` | selection `fallback_to_template \| skip_event`, default `fallback_to_template` | Behaviour when AI is disabled, denied, or fails |
| `severity` | selection `info \| warning \| critical` | UI badge and ordering only |
| `sequence` | integer, default 10 | Evaluation order |

### 4.2 `event.log`

| Field | Type | Purpose |
| :--- | :--- | :--- |
| `rule_id` | many2one `event.rule` | Source rule |
| `state` | selection `pending \| sent \| failed \| suppressed \| awaiting_human` | Three-phase external I/O state plus checkpoint state |
| `trigger` | selection `event \| cron` | Origin of the evaluation |
| `record_model` | char | Target model name |
| `record_res_id` | integer | Target record id |
| `channel_id` | char | Resolved channel id or `in_app:<target>` |
| `envelope_id` | char | `MessageEnvelope.id` |
| `idempotency_key` | char | Dedup key passed to `MessageService` |
| `correlation_id` | char | Ties all channel logs of one evaluation |
| `recipients` | text | Rendered recipient list |
| `subject` | char | Rendered subject |
| `detail` | text | Receipt detail or error message |
| `retry_count` | integer | Dispatch attempts |
| `agent_session_id` | integer | `ai.agent.session` id when `agent_mode != none` |
| `agent_run_id` | integer | `ai.agent.run` id for the analysis step |
| `agent_state` | char | Session state at dispatch time |
| `approval_state` | selection `not_required \| pending \| approved \| revised \| rejected` | Human checkpoint decision |
| `created_at` / `sent_at` | datetime | Audit timestamps |

**Decision on adding `ir.actions.server` state**: add `event_evaluate` as a declared server-action kind in `ServerActionService`, carrying `event_rule_id`. Evaluation reads `event.rule` through the caller `Env`, so ACL/field groups/record rules apply to both the rule and the target records.

## 5. Execution Contract

### 5.1 Trigger → Evaluation

- **Event mode**: `AutomationService.run` matches a `base.automation` row for `(trigger, model, fields)` and invokes `ir.actions.server.run` with `active_model`, `active_id`, `active_ids`. The server action calls `EventService.evaluate` with an `BusinessEvent(trigger_mode="event", model, ids, changed_fields)`.
- **Cron mode**: `JobQueue` discovers a due `ir.cron` row, runs its `ir.actions.server` with a fresh lease, and passes an `BusinessEvent(trigger_mode="cron", model, ids=[])`. `EventService` evaluates `domain` over the rule's `model_id` using the caller `Env`.
- **Reentry**: `event.log` writes and `in_app` notifications must not re-trigger `base.automation` (use `skip_automation` context or exclude `event.log` / `mail.message` from event rules), mirroring `AutomationService.MAX_DEPTH = 5`.

### 5.2 Condition Evaluation

`domain` is parsed as a literal domain (no `safe_eval`, no dynamic code), compiled via `Domain.compile`, and applied to a `search` on the target model inside the caller `Env`. Record rules, field groups and R18 `allowed_company_ids` are enforced by the ORM; an inaccessible record is never selected or read. Event rules evaluate **Persisted State only**; unsaved Web Client Draft State from `docs/AI-NATIVE-UI-UX.md` is never used as an event trigger or fact.

### 5.3 Recipient and Template Resolution

- `users`: explicit `res.users` ids resolved to their email / in-app notification target; access checked via `Env`.
- `record_field`: read a `many2one` / `many2many` `res.users` path on each matched record.
- `email_field`: read a char email path on each matched record (validated, bounded).
- Templates support plain `{{field}}` dot-path substitution from the matched record only. Values are escaped for the target channel; no template compilation, no expression evaluation, no raw HTML. Body is bounded by `MessageEnvelope.MAX_BODY_BYTES` (64 KiB), subject by 1024 chars, recipients by `MAX_RECIPIENTS` (64).

### 5.4 Dedup and Idempotency

`idempotencyKey = sha256(rule_id | record_res_id | channel_id | dedup_bucket | template_hash)`, where `dedup_bucket` is `0` when `dedup_minutes = 0` and `floor(event_time / dedup_minutes)` otherwise. `MessageService.send` already deduplicates by `(channel, idempotencyKey)` for non-`FAILED` receipts; `EventService` consults `event.log` for the same key before dispatching and records `suppressed` rows so suppression is visible in the Web Client.

### 5.5 Two-Phase External I/O

External delivery is non-reversible, so it is decoupled from the caller's business transaction:

1. **Phase 1 — Reserve**: create `event.log` rows with `state = pending` and a stable `correlation_id` in an independent commit; never hold a business transaction open across network I/O.
2. **Phase 2 — Deliver**: call `MessageService.send(env, envelope, channelIds)`. `MessageService` enforces `Neutralization.assertEgressAllowed(env, "message.channel")` and each channel enforces `message.<kind>`; retries and per-channel receipts are handled there.
3. **Phase 3 — Persist**: write `sent` / `failed`, `detail`, `retry_count`, `sent_at` to each `event.log` row in its own commit.

If the process dies between phases, `pending` rows remain visible in the delivery history and can be replayed explicitly by an operator action (no silent auto-retry of non-idempotent side effects). The optional AI stage (§5.7) runs **before** Phase 1 and commits its own session state on the system `Env` used by `AgentSessionService`, so it also never holds a business transaction open across LLM egress.

### 5.6 In-App Channel

Add `InAppChannel implements MessageChannel` in `src/jodoo/core/message/` so in-app delivery uses the same egress choke point, envelope validation and receipt path as email/SMS/webhook. It writes the notification to the configured `in_app_target` (`message_center` / `chatter` / `bus`) using the recipient's `Env` and returns a `DeliveryReceipt`. No second notification stack.

### 5.7 AI Orchestration Stage

When `agent_mode != none`, `EventService` invokes an optional agent stage between recipient resolution and template rendering. It reuses R21/R46/R49/R50/R54 runtime primitives and the `docs/AI-NATIVE-UI-UX.md` contracts; it does not introduce an AI queue or a new channel.

| Mode | Behaviour | Egress authority |
| :--- | :--- | :--- |
| `none` | Pure deterministic template delivery (default) | Rule-declared channels only |
| `enrich` | Runs the declared `AiSkillSpec` to produce a bounded summary (for example "why is this task overdue") injected as `{{agent.summary}}` | Read-only analysis; no recipient or channel change |
| `decide` | Agent may additionally propose recipients / channels / wording, but the proposal enters `awaiting_human` and requires `approval_policy = human_on_egress` | No send until human approval |

**Execution contract**

1. **Skill-first**: the rule names one allowlisted `AiSkillSpec` (`agent_skill`) and one `AgentRoleService` role (`agent_role`); the UI never presents a Tool picker to the event rule author.
2. **ACL intersection**: run on `AgentRoleService.delegatedEnv(env, agentUid, onBehalfOfUid)` so effective access is agent uid intersected with the delegating human uid, with `skip_agent_trigger` set. Never `sudo`.
3. **Context**: pass the matched `record_model` / `record_res_id` and the rule's domain as Business Context; the server derives Execution Context from `Env` and `env.reg.generation`. No client-declared `uid`, company scope or ACL.
4. **Bounded execution**: use `agent_max_iterations`, `agent_max_wall_millis`, `Neutralization.assertEgressAllowed(env, "ai.objective.trigger")` and `ai.provider` egress gate; generation mismatch pauses the session (`paused`) rather than resuming stale context. `ai.enabled=false` fails closed.
5. **Durable transcript**: `AgentSessionService.create` / `advance` records `ai.agent.session` / `ai.agent.run` / `ai.agent.message`; `event.log` stores `agent_session_id`, `agent_run_id`, `agent_state` and `approval_state`.
6. **Human checkpoint**: `awaiting_human` / `pending` approval creates or links an R54 Handoff Page bound to the operator; `handoff` accepts `approve`, `revise`, `reject`, `migrate` as defined in `AgentSessionService`. `MessageService.send` is called only after an `approved` / `revised` decision and Server Revalidation of the target record state (§9.2 of `docs/AI-NATIVE-UI-UX.md`).
7. **Untrusted output**: the agent summary is escaped, capped (default 4096 chars) and never treated as authority to expand recipients, channels or permissions beyond the rule declaration. `on_agent_failure` applies on provider error, neutralization denial, timeout or budget exhaustion.
8. **Loop prevention**: set `skip_automation`, `skip_agent_trigger` and `skip_webhook_events` in the context of all `event.log` and `in_app` writes, so a notification never re-enters `base.automation`, `AgentObjectiveService.onEvent` or webhook routing.

**Relationship with R49 objectives**: `AgentObjectiveService.onEvent` may itself trigger an `event.rule` through a declared tool, and an `event.rule` may invoke a Skill on the same business event. Both use `correlation_id` plus the singleton-key pattern so a single event produces at most one durable event evaluation per `(rule, event, record)`.

## 6. Boundary with AI RPA

This design is **event-driven AI-assisted business orchestration**, not AI RPA. The distinction is architectural, not a matter of degree:

| Dimension | AI RPA | This design |
| :--- | :--- | :--- |
| Trigger source | Simulates human UI actions (click, type, screen scraping) | Business events from `base.automation` and schedules from `ir.cron` |
| Execution path | Bypasses business APIs, relies on DOM / screen coordinates | Every read and write goes through the caller `Env` (ACL, field groups, record rules, company scope) and `ir.actions.server` |
| Role of AI | Decides and performs UI actions | Produces bounded analysis / proposals; deterministic code performs execution |
| External side effects | Direct requests and data mutation | Single `MessageService` egress choke point with `Neutralization` and per-channel `DeliveryReceipt` |
| Audit and recovery | Weak; replay depends on UI state | Durable `ai.agent.session` / `ai.agent.run` / `event.log`, checkpoint decisions, explicit replay |

**Four red lines** — crossing any one turns this into AI RPA and violates invariants 9 and 22 and the neutralization gate:

1. Driving Web Client DOM, simulating clicks, or filling forms on behalf of a user.
2. Allowing `agent_mode = decide` to write business models or execute external side effects without human confirmation.
3. Letting the agent dynamically compose domains, generate code, or pick arbitrary tools outside the declared `AiSkillSpec` allowlist.
4. Using `sudo` to bypass the caller's `Env` for condition evaluation, recipient resolution, or template reads.

**Convergence rule**: AI stays in the role of explaining, classifying, summarizing and proposing; execution belongs to deterministic `ir.actions.server` and `MessageService`. `decide` keeps `approval_policy = human_on_egress` mandatory, agent proposals never expand recipients or channels beyond the rule declaration, and every write passes Server Revalidation. If multi-step business action orchestration is needed later, extend R49 `AgentObjectiveService` with its bounded tool allowlist, budgets and checkpoints — do not evolve `event.rule` into a general-purpose RPA script runner.

## 7. Security and Failure Boundaries

- **No implicit elevation (invariant 22)**: condition evaluation, recipient reads and template reads run on the caller's `Env`; AI analysis runs on `AgentRoleService.delegatedEnv` (agent uid ∩ delegating human uid). Only `event.log` receipt persistence and `pending` reservation use a root `Env`, strictly for audit writes — never for reading business records or expanding recipients.
- **AI fail-closed**: `ai.enabled=false` by default; when `agent_mode != none` and AI is disabled or egress is denied by `Neutralization`, no provider call is made and `on_agent_failure` is applied with a plain `event.log` reason.
- **Fail-closed egress**: `Neutralization` gates `message.channel`, `message.<kind>`, `ai.objective.trigger` and `ai.provider`; denial produces a `failed` log with a plain reason, never a silent drop or bypass.
- **No dynamic evaluation**: domain literal + `{{field}}` placeholder only; no `safe_eval`, no template compilation, no class loading, no inline HTML. Agent output is untrusted escaped text, never an authorization source.
- **Hostile input**: all recipient strings, subjects, bodies and log details are bounded and escaped; CSP-safe UI rendering with no inline styles.
- **No silent writes**: the only business-data write is the notification record chosen by `in_app_target`; no target record is mutated.
- **Failure isolation**: one failing channel yields a `failed` `event.log` row without aborting other channels or the caller's business operation.

## 8. Web Client Design

Follows `docs/WEB-CLIENT-SPEC.md` (`JWC-COMP-004`, `JWC-VIEW-010`, `JWC-SHELL-003`), invariant 43 and `docs/WEB-DESIGN-SYSTEM.md`. Delivered as a new addon `event` (depends on `base`, `mail`, `web`, `message_center`; owns `views/event_views.xml`, `static/src/js/`, `static/src/xml/`, `static/src/css/`, `manifest.toml`, `[assets] web.assets_backend`), with a top-level root menu so it appears on Home alongside other applications.

### 8.1 Standard View Descriptors

| Model | Views | Key content |
| :--- | :--- | :--- |
| `event.rule` | `list`, `form`, `search` | List: `name`, `active`, `model_id`, `trigger_mode`, `channels`, `agent_mode`, `dedup_minutes`, `severity`. Form: statusbar `active`; groups for Trigger & Condition, Recipients, Channels & Templates, Suppression, AI Orchestration; object buttons `action_test_rule` (dry-run preview, no send) and `action_toggle_active`. Search: filters `Active`, `Cron`, `Event`, `AI Assisted`, `Critical`; group by `model_id`, `trigger_mode`, `agent_mode`. |
| `event.log` | `list`, `form`, `search` | List: `created_at`, `rule_id`, `state`, `trigger`, `record_model`, `record_res_id`, `channel_id`, `agent_state`, `approval_state`, `recipients`, `detail`. Form: full envelope metadata, `correlation_id`, `idempotency_key`, `agent_session_id` / `agent_run_id` links to `ai.console`, `approval_state`, `detail`; object button `action_replay` for `pending` / `failed` rows. Search: filters `Failed`, `Pending`, `Sent`, `Suppressed`, `Awaiting Approval`; group by `state`, `rule_id`, `channel_id`. |

### 8.2 Composed Components

Minimal component count, split by state boundary rather than visual element:

- `event.EventRuleForm` — layout orchestrator mounting `event.EventTriggerSection`, `event.EventDeliverySection`, `event.EventAgentSection`, and `event.EventPreviewPanel` into `[data-slot]` hosts via `Component.add(child, "slot")`.
- `event.EventAgentSection` — configures `agent_mode`, `agent_role`, `agent_skill` (allowlisted picker from `ai_agent_skill_list`), prompt template, budgets, approval policy and failure policy; shows a plain warning when `ai.enabled=false`.
- `event.EventPreviewPanel` — renders the dry-run result (matched records, resolved recipients, rendered subject/body, optional agent summary, dedup decision and approval requirement) from `action_test_rule`; no send.
- `event.EventLogList` — delivery history with state badges (`pending`, `sent`, `failed`, `suppressed`, `awaiting_human`), agent session link and replay action.

All components use external `t-name` QWeb templates referenced by `static get template()`, `props` / `env` for data, and `--glass-*`, `--radius-*`, `--shadow-*`, `--ok` / `--warn` / `--error` tokens from `docs/WEB-DESIGN-SYSTEM.md`. Status is always text plus semantic color, never color alone. `web.HtmlEditor` is not used in Phase 1 because templates are plain text with `{{field}}` placeholders; if rich HTML bodies are introduced later, reuse `web.HtmlEditor` rather than adding a new editor.

### 8.3 Navigation

`event` root menu opens `event.action_event_rule_list`; `event.log` is reachable from a form smart button / side action and from its own menu entry under the same application. Home shows the `event` application card using the built-in default app icon unless an icon is supplied.

## 9. Implementation Phases and Gates

| Phase | Deliverables | Gate |
| :--- | :--- | :--- |
| **P1 — Core contract** | `event.rule` / `event.log` model definitions, `event_evaluate` server action kind, `EventService.evaluate`, `InAppChannel`, two-phase logging | `features/event_system.feature` + Java BDD: condition domain, ACL denial, recipient resolution, template escaping, dedup, neutralization denial, three-phase log; `./run-tests.sh` green |
| **P2 — Trigger composition** | `base.automation` and `ir.cron` wiring, cron interval/due-job evaluation, reentry guard | Gherkin scenarios for event and cron triggers, no duplicate fire, no business rollback on channel failure; `./run-tests.sh` green |
| **P3 — AI-assisted orchestration** | `agent_mode` (`enrich` / `decide`), `AiSkillSpec` invocation on `delegatedEnv`, bounded budgets, generation guard, R54 approval checkpoint, `skip_*` loop prevention | Gherkin/BDD for `ai.enabled=false` fail-closed, ACL intersection, untrusted/escaped agent output, checkpoint approve/revise/reject, no send before approval, no trigger loop; `./run-tests.sh` green |
| **P4 — Web Client** | `event` addon views, actions, menus, composed QWeb components, dry-run preview, AI session and approval display | JS tests for components and escaping, browser screenshots in light/dark themes, full suite green |
| **P5 — Hardening** | Replay of `pending` / `failed` logs, channel catalog UI, i18n catalogs, accessibility and responsive UAT | Full JS/Java suite, 360/768/1280 px UAT, screenshot baseline update |
| **P6 — Orchestration control plane (§11)** | `event.orchestration` / `event.orchestration.step` / `event.run` / `event.run.step`, `OrchestrationService`, fixed step-kind allowlist, run state machine, cron-driven `wait` wakeup, operator control actions, composed Web Client timeline | Gherkin/BDD for one-event multi-step ordering, `waiting_human` gate, no duplicate send on wakeup/replay, step failure policies, pause/resume/cancel/replay, full `./run-tests.sh` PASS |

Each phase ships Gherkin scenarios, TDD red→green→refactor tests in the area's existing test files, English Conventional Commit, and `./run-tests.sh` PASS with no external network call.

## 10. Open Decisions to Confirm

1. **Channel selection granularity**: comma-separated `MessageService` channel ids in `event.rule.channels` (simple, no extra model) versus a dedicated `event.channel` configuration model with per-channel templates and credentials.
2. **Template syntax**: plain `{{field}}` placeholders only, or structured JSON templates per channel.
3. **Multiple rules per model/trigger**: allow all matching rules to fire independently (default, each with its own `correlation_id`) versus first-match-only.
4. **Cron ownership**: auto-create a private `ir.cron` row per cron rule, or require the administrator to link an existing `ir.cron`.
5. **Default AI mode**: `agent_mode = none` by default (deterministic rules first), with `enrich` opt-in per rule; `decide` restricted to `approval_policy = human_on_egress`.
6. **Agent identity**: use a dedicated non-interactive agent role per event domain versus reusing an existing R47 agent user with `on_behalf_of_uid` bound to the rule author.
7. **Orchestration authoring surface (§11)**: declarative step lines in `event.orchestration.step` editable in the Web Client versus a fixed catalog of pre-approved templates selected by name.
8. **Run retention (§11)**: keep completed runs indefinitely with `event.log`, or apply a bounded retention window with operator export before purge.
9. **Cron wait granularity (§11)**: rely on due `ir.cron` discovery at a configured minimum interval, or create a dedicated `ir.cron` row per waiting run.
10. **Default step failure policy (§11)**: `fail_run` (strict, predictable) versus `skip_step` (best effort) for a `notify` step whose channel fails.

## 11. Multi-Stage Event Orchestration (Control Plane)

### 11.1 Why Automations Alone Feel Uncontrollable

`base.automation` and `ir.cron` are **trigger primitives**: they decide *when* to call an `ir.actions.server`, then forget the event. `event.rule` + `event.log` add condition, recipient, template, dedup and per-delivery audit for **one send**, but they have no object that owns the whole life of one business event across several dependent stages.

Consider "a task becomes overdue": detect it, ask an AI skill to summarize the cause, wait for a human to confirm the summary, notify the responsible user in-app and by email, wait two working days, recheck whether the task is still overdue, and escalate to the manager with a different channel. Today that requires several automation rules, several server actions, several `event.rule` rows and manual correlation through `event.log.detail`. There is no single answer to "which stage is this event in, who approved it, what failed, and what happens if I replay it?".

**Design decision**: add an explicit orchestration control plane *above* the existing primitives. It owns order, stage gates, waiting, recovery and observability for one event; it does not replace `base.automation`, `ir.cron`, `ir.actions.server`, `MessageService`, `AgentSessionService` or R54 Handoff Pages. `event.rule` remains the unit of *what to send, to whom, through which channel, with what dedup*; orchestration is the unit of *in what order, under which gates, with which recovery*.

### 11.2 Logical Architecture

```text
base.automation (event) --> ir.actions.server (state = event_evaluate)
ir.cron (schedule)      --> ir.actions.server (state = event_evaluate)
                                     |
                                     v
                        EventService.evaluate(Env, BusinessEvent)
                          |
                          +-- no linked orchestration -> single-stage delivery (§5)
                          |
                          +-- linked orchestration -> OrchestrationService
                                                      start(Env, BusinessEvent) or
                                                      wake(Env, run_id)
                                                             |
                                                             v
                                              event.run (1 per event)
                                                +-- 01 condition  (Env domain)
                                                +-- 02 ai_enrich  (delegatedEnv + AiSkillSpec)
                                                +-- 03 human_approve (R54 Handoff Page)
                                                +-- 04 notify     (event.rule -> MessageService)
                                                +-- 05 wait       (ir.cron wakeup, no thread sleep)
                                                +-- 06 recheck    (Env revalidation)
                                                +-- 07 escalate   (event.rule)
                                                +-- 08 close
                                                       |
                                          correlation_id ties every step,
                                          event.log, ai.agent.session and
                                          Handoff Page of this event
```

**Composition contract**: a trigger starts or wakes at most one `event.run` per `(orchestration, trigger, model, res_id, dedup_bucket)`. Every `notify` / `escalate` step calls `EventService.evaluate` with an `event.rule` reference; external I/O still happens only through `MessageService` with the §5.5 three-phase `event.log` reservation. `wait` steps never block a worker thread: they set `state = waiting_timer`, `wake_after` and let due-job discovery on `ir.cron` call `OrchestrationService.wake` in a fresh lease.

### 11.3 Data Models

`BusinessEvent` remains an in-memory value object; §2's rejection of a generic persisted `event` model still holds. Orchestration adds four small models in the same `event` addon:

#### 11.3.1 `event.orchestration` (definition)

| Field | Type | Purpose |
| :--- | :--- | :--- |
| `name` | char, required | Human-readable orchestration label |
| `active` | boolean, default true | Archive without affecting existing runs |
| `model_id` | many2one `ir.model`, required | Target model of the event |
| `trigger_mode` | selection `event \| cron`, required | Which primitive starts a run |
| `event_trigger` / `trigger_field_ids` | selection / text | Mirrors `base.automation` when `trigger_mode = event` |
| `domain` | text, default `"[]"` | Literal domain evaluated on caller `Env` before step 1 |
| `dedup_minutes` | integer, default 0 | Event-level suppression bucket |
| `step_ids` | one2many `event.orchestration.step` | Ordered, versioned step definitions |
| `on_step_failure` | selection `fail_run \| skip_step \| await_operator`, default `fail_run` | Default recovery policy inherited by steps |

#### 11.3.2 `event.orchestration.step` (ordered definition line)

| Field | Type | Purpose |
| :--- | :--- | :--- |
| `orchestration_id` | many2one `event.orchestration`, required, ondelete cascade | Parent definition |
| `sequence` | integer, required | Deterministic order; duplicate sequence rejected |
| `name` | char, required | Step label shown in run timeline |
| `kind` | selection `condition \| ai_enrich \| ai_decide \| human_approve \| notify \| wait \| recheck \| escalate \| close` | Fixed, bounded step-kind allowlist |
| `rule_id` | many2one `event.rule` | Required for `notify` / `escalate`; `action_test_rule` can preview it |
| `domain` | text | Literal domain for `condition` / `recheck` |
| `agent_role` / `agent_skill` / `agent_prompt_template` / `agent_max_iterations` / `agent_max_wall_millis` | char / char / text / integer / integer | AI step inputs, mirroring `event.rule` §4.1 |
| `wait_minutes` | integer | Duration for `wait` via `ir.cron` wakeup |
| `on_failure` | selection `inherit \| fail_run \| skip_step \| retry_bounded \| await_operator`, default `inherit` | Per-step override |
| `max_retries` | integer, default 0 | Bound for `retry_bounded` |

**No executable payload**: a step never stores Python/Java source, a dynamic domain expression or a tool list. Publishing a definition validates the step graph (allowed kind transitions, required `rule_id` for send kinds, mandatory `human_approve` after `ai_decide`, no `wait` after `close`) and freezes a `definition_hash` on each run so mid-flight edits never rewrite an active instance.

#### 11.3.3 `event.run` (one event instance)

| Field | Type | Purpose |
| :--- | :--- | :--- |
| `orchestration_id` | many2one `event.orchestration` | Source definition |
| `definition_hash` | char | Frozen step graph hash at start time |
| `state` | selection `running \| waiting_human \| waiting_timer \| paused \| done \| cancelled \| failed` | Run-level state machine |
| `trigger` | selection `event \| cron` | Origin |
| `record_model` / `record_res_id` | char / integer | Business record that started the run |
| `correlation_id` | char | Shared across all steps, `event.log`, `ai.agent.session`, Handoff Pages |
| `singleton_key` | char, indexed | `sha256(orchestration_id \| trigger \| model \| res_id \| dedup_bucket)`; unique for non-terminal runs |
| `active_step_id` | many2one `event.run.step` | Current step for timeline and operator focus |
| `started_at` / `wake_after` / `finished_at` | datetime | Lifecycle timestamps; `wake_after` drives `ir.cron` |
| `failure_reason` | text | Plain, bounded final error detail |

#### 11.3.4 `event.run.step` (per-step state)

| Field | Type | Purpose |
| :--- | :--- | :--- |
| `run_id` | many2one `event.run`, required, ondelete cascade | Parent run |
| `step_id` | many2one `event.orchestration.step` | Immutable definition reference |
| `sequence` | integer | Copied from definition |
| `state` | selection `pending \| ready \| running \| awaiting_human \| waiting_timer \| done \| skipped \| failed` | Step state machine |
| `attempt` | integer | Bounded retry counter |
| `idempotency_key` | char | `sha256(run_id \| step_id \| attempt_bucket)` passed to `EventService` / `MessageService` |
| `handoff_page_id` / `agent_session_id` / `agent_run_id` | integer / integer / integer | Links to R54 checkpoint and R46 session |
| `event_log_ids` | one2many-like relation via `correlation_id` | Delivery receipts produced by this step |
| `detail` | text | Plain, bounded decision or error text |
| `started_at` / `finished_at` | datetime | Step timestamps |

### 11.4 Execution and Control Semantics

- **One step at a time**: `OrchestrationService.advance` advances a run by at most one ready step under a lease and a `generation` check, mirroring `AgentService.advance`. A generation mismatch pauses the run (`paused`) rather than resuming with stale metadata.
- **Condition and recheck**: `condition` and `recheck` compile only literal domains and run on the caller `Env`; `recheck` is mandatory after any `wait` or `human_approve` stage before a subsequent `notify` / `escalate` step, implementing Server Revalidation from `docs/AI-NATIVE-UI-UX.md`.
- **Human gate**: `human_approve` creates or links an R54 Handoff Page bound to one Operator and Operator Principal; `approve` / `revise` / `reject` / `migrate` are the only accepted decisions. `reject` moves the run to `cancelled` or to a declared `escalate` step; no send occurs before an `approved` / `revised` decision.
- **AI gate**: `ai_enrich` / `ai_decide` run on `AgentRoleService.delegatedEnv` with a declared `AiSkillSpec`, bounded budgets and `skip_agent_trigger`. `ai_decide` requires a following `human_approve` step and can never expand recipients, channels or permissions beyond the referenced `event.rule`. `ai.enabled=false` follows the failure policy with no provider call.
- **Wait without blocking**: `wait` persists `wake_after`, sets `state = waiting_timer` and returns; `ir.cron` due-job discovery wakes the run in a fresh lease. On wakeup the singleton key and step idempotency key prevent duplicate sends.
- **Failure isolation and policy**: per-step `on_failure` chooses `fail_run`, `skip_step`, `retry_bounded` (capped by `max_retries`) or `await_operator` (`state = paused` with an operator action). One failed channel never blocks unrelated steps unless `fail_run` is chosen, and never rolls back the caller's business transaction (§5.5).
- **Loop prevention**: `skip_automation`, `skip_agent_trigger` and `skip_webhook_events` are set on all orchestration state writes, `event.log` reservations and `in_app` notifications, so a run cannot re-trigger itself or `AgentObjectiveService.onEvent`.
- **Authority**: reads and decisions use the caller `Env` (ACL, field groups, record rules, R18 company scope); AI uses `delegatedEnv` (§5.7). Only run/step state and `event.log` reservation use a root `Env`, strictly for durable audit writes. No `sudo` on business reads or recipient resolution.

### 11.5 Operator Control Surface

All control actions are explicit methods on `event.run`, executed on the caller `Env` with ACL enforcement and recorded as `event.log`-style audit entries carrying `correlation_id` and the operator uid:

| Action | Allowed states | Effect |
| :--- | :--- | :--- |
| `action_pause` | `running`, `waiting_human`, `waiting_timer` | Freeze the run without deleting pending Handoff Pages or timer wakeups; wakeups become no-ops while paused |
| `action_resume` | `paused` | Revalidate `definition_hash` and `generation`, then resume from `active_step_id` |
| `action_cancel` | any non-terminal | Mark `cancelled`, cancel pending wakeups and expire unused Handoff Pages |
| `action_replay_step` | `failed`, `skipped`, `await_operator` | Re-run one step with a new `attempt_bucket`; step idempotency prevents a duplicate send if the earlier attempt actually succeeded |
| `action_retry_failed` | `failed` | Replay from the first non-`done` step |
| `action_skip_step` | `failed`, `await_operator` | Mark `skipped` and advance only when `on_failure` permits operator override |

### 11.6 Web Client and Boundary

- **Views**: `event.orchestration` list/form/search with ordered `step_ids` lines; `event.run` list/form/search with state filters (`Running`, `Waiting for Approval`, `Waiting for Timer`, `Paused`, `Failed`, `Done`), `correlation_id`, `active_step_id`, `wake_after`, linked `event.log` rows, `ai.agent.session` / `ai.agent.run` links and Handoff Page links; operator action buttons from §11.5.
- **Composed components**: `event.OrchestrationTimeline` (run-level stage progression) and `event.RunStepsPanel` (per-step state, attempt, detail, log/session links), mounted via `[data-slot]` and `Component.add(child, slot)` using external `t-name` QWeb templates and `--glass-*` / `--ok` / `--warn` / `--error` tokens per `docs/WEB-DESIGN-SYSTEM.md` and invariant 43. State is always text plus semantic color.
- **AI RPA boundary (§6)**: the fixed step-kind allowlist, the absence of executable payloads, the mandatory `human_approve` after `ai_decide`, `delegatedEnv` only, and the single `MessageService` egress choke point keep orchestration inside event-driven AI-assisted business orchestration. Multi-step business mutations still belong to R49 `AgentObjectiveService` with its bounded tool allowlist, not to `event.orchestration`.
- **Backward compatibility**: §1–§10 define the single-stage core of the Event System; §11 adds an opt-in multi-stage control plane over the same `event.rule` / `event.log` / `MessageService` primitives, delivered in P6.
