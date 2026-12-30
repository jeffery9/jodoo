# Generic Alert System — Architecture and Design

**Status**: Planning and design document (no implementation yet)
**Scope**: Declarative, reusable alert rules that fire on scheduled (`ir.cron`) or event (`base.automation`) conditions and deliver notifications through in-app and external channels (`MessageService`), with Web Client rule configuration and delivery history.
**Related documents**: `docs/ROADMAP.md` (proposed R56), `docs/WEB-CLIENT-SPEC.md` (`JWC-COMP-004`, `JWC-SHELL-003`, `JWC-VIEW-010`), `docs/WEB-DESIGN-SYSTEM.md`, `docs/MODULE-LIFECYCLE.md`, `docs/AGENT-HANDOFF-PAGE-SPEC.md` (two-phase external I/O precedent), `AGENTS.md` invariants 9, 22, 43.

## 1. Problem and Goal

Today the three building blocks exist but are not composed:

| Primitive | Current capability | Gap |
| :--- | :--- | :--- |
| `base.automation` (`src/jodoo/core/ir/AutomationService.java`, R29) | `on_create` / `on_write` / `on_unlink` rules with `trigger_field_ids`, bounded reentry depth 5, invoking `ir.actions.server` on caller `Env` | No `on_time` trigger; no condition evaluation beyond trigger/field match; no recipient or channel semantics |
| `ir.cron` (`src/jodoo/core/worker/WorkerDefs.java`, `JobQueue.java`) | Due-job discovery by `nextcall`, `interval_type` / `interval_number`, `numbercall`, `doall`, lease-based execution via `ir.actions.server` | No declarative condition or notification payload |
| `MessageService` (`src/jodoo/core/message/MessageService.java`, R33) | Channel-neutral `MessageEnvelope`, `SmtpEmailChannel`, `MailboxEmailChannel`, `HttpGatewayChannel` (`sms`, `webhook`, `push`, `chat`), independent `DeliveryReceipt`, bounded retries, `idempotencyKey` dedup, `Neutralization` egress gate | No rule definition, no recipient resolution, no in-app channel, no durable per-delivery audit model |

A business user who wants "when a task is overdue, notify the responsible user in-app and by email, at most once per day" must currently hand-wire an automation rule, a server action, Java code, channel ids and an ad-hoc log.

**Goal**: one declarative `alert.rule` that composes those primitives without duplicating any of them, plus `alert.log` for durable delivery evidence and standard Web Client views for rule configuration and delivery history.

## 2. Model Choice: `alert.rule` + `alert.log` vs a Generic `event` Model

| Option | Verdict | Reason |
| :--- | :--- | :--- |
| **A. `alert.rule` + `alert.log`** | **Recommended** | Adds only the two concepts actually missing: declarative rule definition and durable delivery audit. Triggering is already `base.automation` / `ir.cron`; transport is already `MessageService`. |
| B. Generic `event` / `event.log` | Rejected for this scope | `base.automation` already is the event trigger engine and `ir.cron` the scheduler. A second generic event bus would duplicate dispatch, reentry control and lease semantics, and still need a rule/subscription model to answer "who gets notified when". |
| C. Pure `base.automation` + `ir.actions.server` | Rejected | Cannot express condition domains, recipient strategy, template, channel policy, dedup window or a queryable delivery history without a persisted rule and log. |

**Design decision**: adopt Option A. A normalized `AlertEvent` Java record (not a persisted `event` model) carries the trigger payload between the source and `AlertService`. If a future cross-module event bus is needed, `AlertEvent` can be backed by it without changing `alert.rule` or `alert.log`.

## 3. Logical Architecture

```text
Trigger Sources
  base.automation (event) --> ir.actions.server (state = alert_evaluate)
  ir.cron (schedule)      --> ir.actions.server (state = alert_evaluate)
                                     |
                                     v
                        AlertService.evaluate(Env, AlertEvent)
                          |
                          +-- 1. Load active alert.rule for model + trigger
                          +-- 2. Evaluate domain against caller Env (ACL / rules / company)
                          +-- 3. Resolve recipients (users / record field / email field)
                          +-- 4. Render subject + body (bounded placeholder substitution)
                          +-- 5. Dedup / suppression check (idempotency key)
                          +-- 6. Reserve alert.log rows (state = pending)
                          +-- 7. Dispatch via MessageService.send(env, envelope, channelIds)
                                     |
                        +------------+------------+---------------+
                        v            v                            v
                   In-app channel  Email channels          HTTP gateway channels
                   (bus /          SmtpEmailChannel         HttpGatewayChannel
                    message_center / MailboxEmailChannel     (sms, webhook, push, chat)
                    chatter)
                        |
                        v
                  alert.log receipt rows (sent / failed / suppressed)
```

**Composition contract**: every `alert.rule` owns one `ir.actions.server` record (`state = alert_evaluate`, `alert_rule_id` reference). Event mode creates a `base.automation` rule pointing at that server action; cron mode creates/links an `ir.cron` row pointing at that server action. The same `AlertService.evaluate` entry point handles both. No new scheduler, no new automation engine, no new HTTP/SMS/email driver.

## 4. Data Models

### 4.1 `alert.rule`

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
| `severity` | selection `info \| warning \| critical` | UI badge and ordering only |
| `sequence` | integer, default 10 | Evaluation order |

### 4.2 `alert.log`

| Field | Type | Purpose |
| :--- | :--- | :--- |
| `rule_id` | many2one `alert.rule` | Source rule |
| `state` | selection `pending \| sent \| failed \| suppressed` | Three-phase external I/O state |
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
| `created_at` / `sent_at` | datetime | Audit timestamps |

**Decision on adding `ir.actions.server` state**: add `alert_evaluate` as a declared server-action kind in `ServerActionService`, carrying `alert_rule_id`. Evaluation reads `alert.rule` through the caller `Env`, so ACL/field groups/record rules apply to both the rule and the target records.

## 5. Execution Contract

### 5.1 Trigger → Evaluation

- **Event mode**: `AutomationService.run` matches a `base.automation` row for `(trigger, model, fields)` and invokes `ir.actions.server.run` with `active_model`, `active_id`, `active_ids`. The server action calls `AlertService.evaluate` with an `AlertEvent(trigger_mode="event", model, ids, changed_fields)`.
- **Cron mode**: `JobQueue` discovers a due `ir.cron` row, runs its `ir.actions.server` with a fresh lease, and passes an `AlertEvent(trigger_mode="cron", model, ids=[])`. `AlertService` evaluates `domain` over the rule's `model_id` using the caller `Env`.
- **Reentry**: `alert.log` writes and `in_app` notifications must not re-trigger `base.automation` (use `skip_automation` context or exclude `alert.log` / `mail.message` from alert rules), mirroring `AutomationService.MAX_DEPTH = 5`.

### 5.2 Condition Evaluation

`domain` is parsed as a literal domain (no `safe_eval`, no dynamic code), compiled via `Domain.compile`, and applied to a `search` on the target model inside the caller `Env`. Record rules, field groups and R18 `allowed_company_ids` are enforced by the ORM; an inaccessible record is never selected or read.

### 5.3 Recipient and Template Resolution

- `users`: explicit `res.users` ids resolved to their email / in-app notification target; access checked via `Env`.
- `record_field`: read a `many2one` / `many2many` `res.users` path on each matched record.
- `email_field`: read a char email path on each matched record (validated, bounded).
- Templates support plain `{{field}}` dot-path substitution from the matched record only. Values are escaped for the target channel; no template compilation, no expression evaluation, no raw HTML. Body is bounded by `MessageEnvelope.MAX_BODY_BYTES` (64 KiB), subject by 1024 chars, recipients by `MAX_RECIPIENTS` (64).

### 5.4 Dedup and Idempotency

`idempotencyKey = sha256(rule_id | record_res_id | channel_id | dedup_bucket | template_hash)`, where `dedup_bucket` is `0` when `dedup_minutes = 0` and `floor(event_time / dedup_minutes)` otherwise. `MessageService.send` already deduplicates by `(channel, idempotencyKey)` for non-`FAILED` receipts; `AlertService` consults `alert.log` for the same key before dispatching and records `suppressed` rows so suppression is visible in the Web Client.

### 5.5 Two-Phase External I/O

External delivery is non-reversible, so it is decoupled from the caller's business transaction:

1. **Phase 1 — Reserve**: create `alert.log` rows with `state = pending` and a stable `correlation_id` in an independent commit; never hold a business transaction open across network I/O.
2. **Phase 2 — Deliver**: call `MessageService.send(env, envelope, channelIds)`. `MessageService` enforces `Neutralization.assertEgressAllowed(env, "message.channel")` and each channel enforces `message.<kind>`; retries and per-channel receipts are handled there.
3. **Phase 3 — Persist**: write `sent` / `failed`, `detail`, `retry_count`, `sent_at` to each `alert.log` row in its own commit.

If the process dies between phases, `pending` rows remain visible in the delivery history and can be replayed explicitly by an operator action (no silent auto-retry of non-idempotent side effects).

### 5.6 In-App Channel

Add `InAppChannel implements MessageChannel` in `src/jodoo/core/message/` so in-app delivery uses the same egress choke point, envelope validation and receipt path as email/SMS/webhook. It writes the notification to the configured `in_app_target` (`message_center` / `chatter` / `bus`) using the recipient's `Env` and returns a `DeliveryReceipt`. No second notification stack.

## 6. Security and Failure Boundaries

- **Caller `Env` (invariant 22)**: condition evaluation, recipient reads and template reads run on the caller's `Env`; no implicit `sudo`. Only `alert.log` receipt persistence and `pending` reservation use a root `Env`, strictly for audit writes — never for reading business records or expanding recipients.
- **Fail-closed egress**: `Neutralization` gates both `message.channel` and `message.<kind>`; denial produces a `failed` log with a plain reason, never a silent drop or bypass.
- **No dynamic evaluation**: domain literal + `{{field}}` placeholder only; no `safe_eval`, no template compilation, no class loading, no inline HTML.
- **Hostile input**: all recipient strings, subjects, bodies and log details are bounded and escaped; CSP-safe UI rendering with no inline styles.
- **No silent writes**: the only business-data write is the notification record chosen by `in_app_target`; no target record is mutated.
- **Failure isolation**: one failing channel yields a `failed` `alert.log` row without aborting other channels or the caller's business operation.

## 7. Web Client Design

Follows `docs/WEB-CLIENT-SPEC.md` (`JWC-COMP-004`, `JWC-VIEW-010`, `JWC-SHELL-003`), invariant 43 and `docs/WEB-DESIGN-SYSTEM.md`. Delivered as a new addon `alert` (depends on `base`, `mail`, `web`, `message_center`; owns `views/alert_views.xml`, `static/src/js/`, `static/src/xml/`, `static/src/css/`, `manifest.toml`, `[assets] web.assets_backend`), with a top-level root menu so it appears on Home alongside other applications.

### 7.1 Standard View Descriptors

| Model | Views | Key content |
| :--- | :--- | :--- |
| `alert.rule` | `list`, `form`, `search` | List: `name`, `active`, `model_id`, `trigger_mode`, `channels`, `dedup_minutes`, `severity`. Form: statusbar `active`; groups for Trigger & Condition, Recipients, Channels & Templates, Suppression; object buttons `action_test_rule` (dry-run preview, no send) and `action_toggle_active`. Search: filters `Active`, `Cron`, `Event`, `Critical`; group by `model_id`, `trigger_mode`. |
| `alert.log` | `list`, `form`, `search` | List: `created_at`, `rule_id`, `state`, `trigger`, `record_model`, `record_res_id`, `channel_id`, `recipients`, `detail`. Form: full envelope metadata, `correlation_id`, `idempotency_key`, `detail`; object button `action_replay` for `pending` / `failed` rows. Search: filters `Failed`, `Pending`, `Sent`, `Suppressed`; group by `state`, `rule_id`, `channel_id`. |

### 7.2 Composed Components

Minimal component count, split by state boundary rather than visual element:

- `alert.AlertRuleForm` — layout orchestrator mounting `alert.AlertTriggerSection`, `alert.AlertDeliverySection`, and `alert.AlertPreviewPanel` into `[data-slot]` hosts via `Component.add(child, "slot")`.
- `alert.AlertPreviewPanel` — renders the dry-run result (matched records, resolved recipients, rendered subject/body, dedup decision) from `action_test_rule`; no send.
- `alert.AlertLogList` — delivery history with state badges (`pending`, `sent`, `failed`, `suppressed`) and replay action.

All components use external `t-name` QWeb templates referenced by `static get template()`, `props` / `env` for data, and `--glass-*`, `--radius-*`, `--shadow-*`, `--ok` / `--warn` / `--error` tokens from `docs/WEB-DESIGN-SYSTEM.md`. Status is always text plus semantic color, never color alone. `web.HtmlEditor` is not used in Phase 1 because templates are plain text with `{{field}}` placeholders; if rich HTML bodies are introduced later, reuse `web.HtmlEditor` rather than adding a new editor.

### 7.3 Navigation

`alert` root menu opens `alert.action_alert_rule_list`; `alert.log` is reachable from a form smart button / side action and from its own menu entry under the same application. Home shows the `alert` application card using the built-in default app icon unless an icon is supplied.

## 8. Delivery Phases and Gates

| Phase | Deliverables | Gate |
| :--- | :--- | :--- |
| **P1 — Core contract** | `alert.rule` / `alert.log` model definitions, `alert_evaluate` server action kind, `AlertService.evaluate`, `InAppChannel`, two-phase logging | `features/alert_system.feature` + Java BDD: condition domain, ACL denial, recipient resolution, template escaping, dedup, neutralization denial, three-phase log; `./run-tests.sh` green |
| **P2 — Trigger composition** | `base.automation` and `ir.cron` wiring, cron interval/due-job evaluation, reentry guard | Gherkin scenarios for event and cron triggers, no duplicate fire, no business rollback on channel failure; `./run-tests.sh` green |
| **P3 — Web Client** | `alert` addon views, actions, menus, composed QWeb components, dry-run preview | JS tests for components and escaping, browser screenshots in light/dark themes, full suite green |
| **P4 — Hardening** | Replay of `pending` / `failed` logs, channel catalog UI, i18n catalogs, accessibility and responsive UAT | Full JS/Java suite, 360/768/1280 px UAT, screenshot baseline update |

Each phase ships Gherkin scenarios, TDD red→green→refactor tests in the area's existing test files, English Conventional Commit, and `./run-tests.sh` PASS with no external network call.

## 9. Open Decisions to Confirm

1. **Channel selection granularity**: comma-separated `MessageService` channel ids in `alert.rule.channels` (simple, no extra model) versus a dedicated `alert.channel` configuration model with per-channel templates and credentials.
2. **Template syntax**: plain `{{field}}` placeholders only, or structured JSON templates per channel.
3. **Multiple rules per model/trigger**: allow all matching rules to fire independently (default, each with its own `correlation_id`) versus first-match-only.
4. **Cron ownership**: auto-create a private `ir.cron` row per cron rule, or require the administrator to link an existing `ir.cron`.
