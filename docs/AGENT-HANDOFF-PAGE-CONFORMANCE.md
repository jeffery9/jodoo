# Agent Handoff Page Conformance Register — jodoo Implementation Alignment

`docs/AGENT-HANDOFF-PAGE-SPEC.md` is the authoritative specification. This document records the jodoo implementation status, verified coverage, implementation gaps and verification results against that specification. The specification itself records contract only (`P5`).

**Current status:** Slice 1 is implemented and verified: the persisted page artifact, immutable versions, bounded document and contract validation, lifecycle transitions, delivered-version freeze, one-time completion, bound-operator Read-only Receipt, append-only CloudEvents audit trail, retention cleanup, active-page limits, external identity binding records and addon uninstall withdrawal. All `JAH-*` requirements that depend on page tokens, channels, delivery, Page Sessions, the isolated Page Runtime, the Page API or agent-driven generation remain open and are listed in §2.

## 1. Implemented baseline and components

### 1.1 Core increments

| Mechanism | Location | Role |
| :--- | :--- | :--- |
| Addon model constraints and immutability | `src/jodoo/core/module/AddonCode.java` (`ModelSpec`), `src/jodoo/core/module/ModuleManager.java` (`defsFor`) | `ModelSpec` carries `sqlConstraints` and `immutable` so Java-defined addon models publish declarative unique constraints and append-only immutability with their generation; the existing 3/4/5-argument constructors stay compatible |
| Stored `many2one` scalar comparability | `src/jodoo/core/meta/Registry.java` (`validateSqlConstraints`, `scalarComparable`) | Stored `many2one` fields are scalar unique-key columns, so unique constraints over relational references validate and enforce like other stored scalars |
| Immutable cleanup path | `src/jodoo/core/orm/Env.java` (`unlink(model, ids, uninstall)`) | Direct unlink of immutable records is rejected; the `uninstall = true` path used by module uninstall and explicit retention cleanup removes append-only records |

### 1.2 Addon components (`addons/ai`)

| Component | Responsibility |
| :--- | :--- |
| `models/AiHandoffDefs.java` | Declares `ai.agent.handoff_page` (state, operator binding, creator/owning references, checkpoint, target, document/version/hash, grant/result contract, token/delivery hashes, delivery status, generation, artifact epoch, lifecycle timestamps, result and decision), `ai.agent.handoff_page.version` (immutable, unique `(page_id, version)`), `ai.agent.handoff_page.audit` (immutable, unique `event_id`, CloudEvents columns) and `ai.agent.external_identity` (unique `(channel, tenant, subject)`, operator mapping, verification method/time, active flag, revocation) |
| `models/HandoffLimits.java` | Configurable bounded limits (`jodoo.ai.handoff.*` system properties) with safe defaults: 512 KiB document, 64 script blocks, 64 style blocks, 100 active pages per creator and per operator, 90-day content retention and a 365-day minimum audit retention |
| `models/HandoffDocument.java` | Untrusted self-contained HTML5 document validation without a third-party parser: `<!DOCTYPE html` and `<html>`/`</html>` structure, UTF-8 byte bound, script/style block bounds, rejection of NUL, external `<script src>`, `<link>`, `<base>`, `<object>`/`<embed>`, meta refresh, CSS `@import`, external CSS `url()`, `srcset` and non-`data:` resource `src`; format whitelist (`text/html; charset=utf-8`), byte count and SHA-256 content hash |
| `models/HandoffJsonSchema.java` | Bounded JSON Schema 2020-12 validator for the page grant and result contract (`type`, `required`, `properties`, `additionalProperties`, `items`, `enum`, `const`, `minItems`/`maxItems`, `minLength`/`maxLength`, `minimum`/`maximum`/`exclusive*`, `pattern`, `uniqueItems`, `allOf`/`anyOf`/`oneOf`/`not`, `$defs`/`$ref` local only), unknown keyword/dialect rejection, depth/node/pattern bounds; grant validation requires `authorization_details` entries with `type = jodoo.model`, an explicit model name, a non-empty allowlisted action set, optional `domain`/`fields`/`companies` and no wildcards; result contract validation requires a top-level `object` schema and validates completion payloads |
| `models/HandoffPageService.java` | Active Record domain service over the caller's `Env`: `createDraft`, `update`, `publish`, `markDelivered`, `complete`, `receipt`, `revoke`, `expire`, `expireDue`, `cleanupRetention`, `appendAudit`; transaction-scoped version/audit writes, operator/creator/target/expiry validation, active-page limits, delivered-version freeze, bound-operator-only completion and receipt, state-transition guards, `access.denied` audit on failures, CloudEvents 1.0 audit events (`specversion`, `event_id`, `source`, `type`, `subject`, `event_time`, secret-free `data_json`), retention cleanup with audited deletion and audit pruning |
| `models/AiHandoffModels.java` | `AddonCode` contribution publishing the four models and the `ai.agent.handoff_page` method layers: `create` delegates to `createDraft`; `write`/`unlink` reject direct mutation; `action_update_version`, `action_publish`, `action_complete`, `action_revoke`, `action_receipt` call the service |
| `security/ir.model.access.csv` | ACL rows for the four addon models |
| `manifest.toml` | Registers `AiHandoffModels`, the addon-owned feature and the Java BDD test |

## 2. Requirement coverage

| Requirement | Status | Covered now | Remaining for full conformance |
| :--- | :--- | :--- | :--- |
| `JAH-PAGE-001` | Partially implemented | Persisted page record created/updated through `Env` with ACL; immutable versions with new version number and content hash; delivered-version freeze; completion records the operated version; terminal states reject content updates | Page Link resolution of the delivered/latest published version; replacement-page invalidation of delivery references, tokens, exchange codes and Page Sessions; token hash issuance |
| `JAH-PAGE-002` | Partially implemented | Single self-contained HTML5 document format, stored bytes and hash per immutable version; validation rejects external subresources; no server-side execution, compilation or Registry mutation | Isolated browser context, sandboxed frame and CSP (`JAH-RUN-001`), minimal client runtime (`JAH-RUN-002`), Page API bridge (`JAH-API-001`) |
| `JAH-PAGE-003` | Implemented for creation and update | Bounded validation with configurable safe-default limits; malformed formats, oversized documents, excessive script/style blocks and hostile JSON fail explicitly with no partial writes; active page limits per creator and operator | Rate-limit `429` responses belong to `JAH-AUDIT-001` and the HTTP slice |
| `JAH-PAGE-004` | Partially implemented | Grant and result contract are JSON Schema 2020-12 validated before create/update, stored immutably with the version, wildcard-free RAR-style `authorization_details`, completion payload validated against the stored contract and decision values | Grant evaluation against operator operations (`JAH-EXEC-001`) |
| `JAH-PAGE-005` | Partially implemented | `draft`/`published`/`completed`/`revoked`/`expired` states and allowed transitions; one-time completion; immutable bound-operator Read-only Receipt with version, document, result and completion metadata; revoked/expired pages render nothing; transitions audited with actor, timestamp and reason | Page Session, link token and embed-reference invalidation on completion/revocation/expiry (sessions and tokens are not implemented yet) |
| `JAH-AUDIT-001` | Partially implemented | Append-only CloudEvents 1.0 audit rows; events for create, update, publish, delivery, completion, receipt access, denial, revocation, expiry, deletion and audit pruning; secret-free `data_json`; 90-day content retention and ≥365-day audit retention with audited deletion/pruning | Per-Page-Operation audit rows, identity verification events, result delivery events, bounded rate limits with `429`/`Retry-After` and oversized-payload rejection |
| `JAH-BIND-001` | Partially implemented | Single operator binding set at creation and immutable through updates; operator must exist, be active and not be an `agent.*` principal; page creation rejects missing/inactive operators | Verification-target binding and agent participation in verification; inactive-operator denial on every later access path |
| `JAH-BIND-002` | Not implemented | — | Verification target binding and agent participation throughout verification |
| `JAH-IDENT-001` | Partially implemented | `ai.agent.external_identity` records with unique `(channel, tenant, subject)` and an operator mapping; page creation validates that the identity is active, verified and bound to the same operator | Dynamic channel identity resolution and anti-spoof verification flow |
| `JAH-IDENT-002` | Partially implemented | Operator must be an active non-agent `res.users` principal; inactive or mismatched identity bindings are rejected | Least-privilege external Operator Principal policy and lifecycle |
| `JAH-CHAN-001` | Not implemented | — | Channel-agnostic Interaction Surface and Handoff Channel contract |
| `JAH-CHAN-002` | Not implemented | — | External channel identity exchange, Page Session, session cookie and CSRF |
| `JAH-DELIV-001` | Not implemented | — | Recipient verification and no agent-chosen recipient |
| `JAH-DELIV-002` | Not implemented | Delivery status/version/reference-hash columns and `markDelivered` service primitive | Descriptor schema, delivery reference redemption, delivery modes and link issuance |
| `JAH-LINK-001` | Not implemented | — | Page Link authentication, leakage protection and forwarding denial |
| `JAH-LINK-002` | Not implemented | — | One-time page access and replay prevention |
| `JAH-RUN-001` | Not implemented | — | Isolated browser/embed context and CSP |
| `JAH-RUN-002` | Not implemented | — | Minimal one-time client runtime independent of the webclient GUI |
| `JAH-API-001` | Not implemented | — | Page API routes, MessageChannel bridge, RFC 9457 errors and generic denial |
| `JAH-EXEC-001` | Not implemented | — | Operator Principal `Env`, ACL and page grant evaluation |
| `JAH-EXEC-002` | Not implemented | — | Allowed API surface, forbidden surfaces and transaction/error parity |
| `JAH-EXEC-003` | Partially implemented | Server-validated atomic completion against the stored result contract; static receipt snapshot at the service layer | Page Runtime completion endpoint and static Read-only Receipt access through the Page API |
| `JAH-GEN-001` | Partially implemented | Draft creation and versioned update service operations with creator identity validation | Agent create/update/revoke authorization rules and idempotency |
| `JAH-GEN-002` | Not implemented | — | Immediate publish and bound delivery |
| `JAH-GEN-003` | Not implemented | — | Handoff checkpoint integration, result return to the owning agent execution and transactional outbox delivery |
| `JAH-REVOKE-001` | Partially implemented | Immediate `revoked`/`expired` state, token/delivery-reference hash clearing, artifact epoch increment, expiry sweep and audited reason | Termination notification to the owning agent execution |
| `JAH-COMPAT-001` | Implemented for this slice | Projection onto ordinary addon-owned ORM models, `Env` transactions, ACL and generation-scoped addon contributions; no second ORM, ACL, query engine or approval state machine | — |
| `JAH-COMPAT-002` | Partially implemented | No regression to existing addons, RPC or webclient contracts; page behavior is confined to the `ai` addon | Page Runtime and embedding boundaries are verified once implemented |
| `JAH-LIFE-001` | Partially implemented | Addon-owned models, records and immutable rows publish and withdraw with the `ai` generation; module uninstall removes append-only rows through the explicit cleanup path; retention cleanup runs in the caller's transaction | Multi-database and multi-worker behavior for handoff endpoints |

## 3. Verification record

- Feature scenarios: `addons/ai/tests/features/agent_handoff_page.feature` (nine scenarios) in 1:1 correspondence with `addons/ai/tests/java/jodoo/addons/ai/AgentHandoffPageBddTest.java`, declared in `addons/ai/manifest.toml` `[tests]`.
- Covered cases: creation with immutable version and CloudEvents audit; versioned update and invalid input rejection; bounded limits and hostile input rollback; lifecycle transitions, delivered freeze, duplicate completion and terminal-state guards; bound-operator-only Read-only Receipt and denied-access audit; retention cleanup and audit pruning; active-page limits per creator and operator; verified external identity binding; addon uninstall withdrawal with unchanged previous generation.
- Full `./run-tests.sh` passes with the Java suite green (including the `ai` addon tests) and the JavaScript suite green.

## 4. Next slices

1. Page grant evaluation and the operator-scoped execution surface (`JAH-EXEC-001`, `JAH-EXEC-002`, `JAH-EXEC-003`).
2. Page Link token, exchange code, Page Session and CSRF (`JAH-CHAN-002`, `JAH-LINK-001`, `JAH-LINK-002`).
3. Page API routes, error contract and the minimal isolated Page Runtime (`JAH-API-001`, `JAH-RUN-001`, `JAH-RUN-002`).
4. Agent create/publish/revoke authorization, idempotency, bound delivery and result outbox (`JAH-GEN-001`, `JAH-GEN-002`, `JAH-GEN-003`, `JAH-DELIV-001`, `JAH-DELIV-002`).
5. Identity resolution/verification flow and channel adapters (`JAH-IDENT-001`, `JAH-IDENT-002`, `JAH-BIND-001`, `JAH-BIND-002`, `JAH-CHAN-001`).
6. Revocation/expiry termination notification and rate limits (`JAH-REVOKE-001`, `JAH-AUDIT-001`).
