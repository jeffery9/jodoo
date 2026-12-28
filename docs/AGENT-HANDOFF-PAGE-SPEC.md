# Agent Handoff Page Specification

This document defines the normative contract for **Agent Handoff Pages**: on-demand, runtime-generated interactive client pages that an AI agent creates when autonomous rule-driven execution requires human input, bound to one predetermined human operator, delivered by the system only to that operator through the agent conversation/chatbox, operated under the operator's own authorized API access to jodoo models, records and business operations, and completed back into the owning agent execution. This document defines the contract only; implementation alignment and known deviations are tracked separately in a conformance register.

## Preamble

### P1. Scope and conformance target

A conforming implementation MUST satisfy every `JAH-*` requirement in this document. The target is:

1. **Agent-first interaction model.** The chatbox is the human entry point for agent sessions. An AI agent executes autonomously according to its configured rules, objectives, tool allowlists and budgets. When execution reaches a human-in-the-loop checkpoint that requires human input (approval, confirmation, data entry, selection, exception handling or another decision), the agent creates an Agent Handoff Page as the task-scoped surface for that human input instead of relying on a fixed web-app screen.
2. An AI agent can create, publish, update and revoke a Handoff Page at runtime, immediately, without a build or deployment step and without a server-side code-generation step.
3. Every Handoff Page and its link are bound to exactly one human operator at creation time; the operator is fixed for the lifetime of the page.
4. The system delivers the page link only to the bound operator and refuses any delivery whose resolved recipient is not that operator; an agent MUST NOT be able to direct the link to another person.
5. The human opens the page link and operates the page under their own authenticated identity; every API call made by the page runs with that operator's `Env`, ACL, record rules, field visibility, company context and transaction semantics.
6. The human's submission or decision is recorded as the page's handoff result and returned to the owning agent session, run or objective through the system, so autonomous execution can resume only from the recorded result.
7. The system durably records every page, its content versions, its operator binding, its delivery attempts, its runtime operations, its completion and its result delivery.

This specification does not remove or redefine the existing web client, its views or administrative/management surfaces; it defines the human-interaction surface for agent-first workflows hosted by the chatbox. Non-business management (installation, configuration, users, permissions) remains outside this contract.

### P2. Normative language

`MUST`, `MUST NOT`, `SHOULD`, and `MAY` carry their RFC 2119/8174 meaning. `JAH-*` identifiers are stable requirement identifiers defined once in the sections below and indexed in §7.

### P3. Terms

- **Agent Handoff Page** — a persisted, versioned, client-side interactive page created by an AI agent at a human-in-the-loop checkpoint. Its canonical persisted record is `ai.agent.handoff_page`.
- **Page Document** — the self-contained client-side content (markup, styles, scripts or a declarative page definition) that renders a Handoff Page. The Page Document is untrusted client-side data.
- **Page Version** — one immutable revision of a Page Document, identified by a monotonically increasing version number and a content hash.
- **Operator** — the single human `res.users` record bound to a Handoff Page and to its link. The Operator is the only human who can open and operate the page.
- **Creator** — the agent role, agent session, agent run or authorized user that created or updated the page.
- **Handoff Checkpoint** — the point in autonomous agent execution at which human input is required. A Handoff Page is the input surface for one checkpoint and MUST record the owning agent session, run or objective and the checkpoint kind.
- **Handoff Result** — the operator's validated submission or decision on a completed Handoff Page, recorded immutably and delivered to the owning agent execution.
- **Page Link** — the URL delivered to the Operator. It is a locator plus an unguessable page token, not a credential that grants the Operator's authority.
- **Page Runtime** — the server route and isolated browser context that serves the Page Document and hosts the page's client-side execution.
- **Page Operation** — any model, record or business operation invoked by the page through the Page API.
- **Chatbox** — the agent conversation shell in which agent sessions run, in which a Page Link is delivered to the bound Operator, and in which the resumed execution is presented.

### P4. Relationship to existing contracts

An Agent Handoff Page is a client-side surface over the existing ORM, access-control, HTTP, agent-runtime and web-client contracts. It MUST reuse the data contracts of `docs/WEB-CLIENT-SPEC.md` and `docs/DEVELOPER-MODEL-API.md`, the three-layer access control of `docs/ACCESS-CONTROL.md`, the session and bearer-token rules of the HTTP layer, the agent session/objective/handoff rules of `docs/AGENT-SKILLS.md` and `AGENTS.md`, and the invariants of `AGENTS.md`. It MUST NOT introduce a second ORM, a second ACL, a second query engine, a second session store, a second approval/handoff state machine or a server-side script interpreter.

### P5. Specification version versus implementation status

This document states the target contract only; it does not record implementation status, verified coverage or gaps. The presence of a code path or a passing internal test does not establish conformance unless the tested behavior is the contract specified here.

---

## 1. Page Artifact, Content and Lifecycle

### 1.1 Page record

**JAH-PAGE-001 — persisted page record.** The system MUST persist every Handoff Page as a first-class ORM record (`ai.agent.handoff_page`) created, updated and read through `Env` with ACL enforcement, containing at least: a stable page id; a title/name; a state; the required bound `operator_id`; the Creator identity (agent role, agent session, agent run or user uid); the owning agent session, run or objective reference; the handoff checkpoint kind (approval, confirmation, input, selection, exception or another declared kind) and optional target business record reference (`res_model`/`res_id`); the Page Document content and its format; the current Page Version number and content hash; the hash of the active page token; the Registry generation at creation; and creation, update, publication, completion, revocation and expiry timestamps. The record MUST be durable once its creating transaction commits and MUST NOT exist if that transaction rolls back.

**JAH-PAGE-002 — untrusted client-side document.** A Page Document MUST be treated as untrusted client-side data. The server MUST NOT execute it as server-side code, template source, scriptlet, expression, Java source or shell command, and MUST NOT interpolate it into server-rendered web-client markup. The Page Document MUST be self-contained and MUST NOT require external origins, external scripts, external stylesheets, remote fonts or third-party embeds; the Page Runtime MUST block such loads by default.

**JAH-PAGE-003 — bounded document and hostile input.** Page creation and update MUST validate the Page Document against bounded limits (maximum byte size, maximum nesting depth, maximum script/style/asset count and maximum page count per creator/operator), reject malformed or unsupported document formats with explicit errors, and never panic, hang or truncate silently on hostile input. Limits MUST be configurable and MUST have safe defaults.

### 1.2 Lifecycle and versioning

**JAH-PAGE-004 — page lifecycle.** A page MUST have the states `draft`, `published`, `completed`, `revoked` and `expired`. Only `published` pages are served by the Page Runtime and accept Page Operations. `draft` pages are not served. `completed` pages MUST reject further state-changing Page Operations and remain readable by the Operator as a recorded handoff until retention cleanup. `revoked` and `expired` pages MUST be immediately unservable and MUST NOT render their content. Every state transition MUST be recorded with actor, timestamp and reason.

**JAH-PAGE-005 — immutable versions.** Every update to a Page Document MUST create a new immutable Page Version with a new version number and content hash; previously published versions MUST NOT be mutated in place. A Page Link MUST resolve the latest published version of its page. A page in `completed`, `revoked` or `expired` state MUST NOT accept content updates. Completion MUST record the Page Version operated by the Operator.

**JAH-PAGE-006 — system recording and audit trail.** The system MUST durably record append-only page events for creation, update, publication, delivery, denied delivery, open, denied access, each Page Operation (at least its model/operation outcome and version), completion/submission, result delivery to the owning agent execution, result delivery failure, cancellation, revocation, expiry and deletion. Each event MUST identify the page id, page version, event type, actor or operator uid where applicable, timestamp, outcome and failure reason. Audit records MUST NOT contain page token plaintext, session secrets, bearer tokens or protected field values. Page metadata MUST be readable by the Operator and authorized system components and MUST NOT be readable by unrelated users.

---

## 2. Operator Binding, Delivery and Result Return

### 2.1 Binding

**JAH-BIND-001 — mandatory single operator.** Every Handoff Page MUST have exactly one bound Operator at creation time, resolved to an existing `res.users` record. The binding MUST be explicit in the page record and MUST NOT be empty, a group, a role, an agent principal or a wildcard. The Operator MUST be immutable for the lifetime of the page: a page created for one operator MUST NOT be rebound to another operator, and serving a different operator requires a new page.

**JAH-BIND-002 — inactive or missing operator.** If the bound Operator is missing, inactive, archived or deleted, the page MUST be denied to every caller and MUST NOT fall back to the Creator, to an anonymous identity or to a superuser. Access denial MUST be audited.

### 2.2 Link and access

**JAH-LINK-001 — link authentication.** A Page Link MUST identify the page and carry an unguessable page token with at least 128 bits of entropy, stored only as a hash. The link alone MUST NOT authenticate the Operator or grant the Operator's authority. Opening a page MUST require a valid page token and an authenticated human session whose uid equals the bound `operator_id`; the server MUST verify both on the page request and on every Page Operation. A session with another uid, an anonymous request, a token-only request, an expired token or a revoked page MUST receive a generic denial without page content, title, operator identity or other metadata.

**JAH-LINK-002 — link leakage protection.** Page responses MUST be non-cacheable, MUST send `Referrer-Policy: no-referrer`, MUST NOT expose the page token in server logs, audit records, error messages, chatbox message storage or web-client storage, and MUST NOT be embeddable by another origin. Page tokens MUST be rotatable and revocable. A Page Link forwarded by the Operator to another person MUST be unusable by that person because the session uid does not match the bound operator; the denied attempt MUST be audited.

### 2.3 Delivery and result return

**JAH-DELIV-001 — recipient verification.** Delivery of a Page Link MUST be system-mediated through an existing jodoo delivery channel (the agent conversation/chatbox, notifications, messaging or another system channel). Before any link is disclosed, the system MUST resolve the delivery recipient to a `res.users` uid and MUST verify that the resolved uid equals the bound `operator_id`. A mismatch, an unresolved or ambiguous recipient, or a channel that cannot identify its human recipient MUST fail closed before the link is exposed or delivered. Every delivery attempt and refusal MUST be recorded in the page audit trail.

**JAH-DELIV-002 — no agent-chosen recipient.** An agent MUST NOT be able to select, override or spoof the recipient of a Page Link. In a conversation-bound agent run, the Operator MUST default to the human owner of that conversation/session, and the system MUST render or send the link only to that Operator. An explicit delivery operation (`deliver(page_id, recipient)`) MUST reject any recipient that does not resolve to the bound Operator and MUST return a failure that does not contain the link. If an agent attempts to emit or send a Page Link to another user, conversation, channel or external address, the system MUST NOT deliver it and MUST audit the blocked attempt. The agent MAY receive the page id, state and a non-transferable link reference for the bound delivery, but MUST NOT receive a capability that bypasses the recipient check.

**JAH-DELIV-003 — result return to the owning execution.** On completion, the system MUST record the Handoff Result immutably and deliver it to the owning agent session, run or objective only through the system channel; the result MUST identify the page id, page version, bound Operator uid, completion timestamp and the validated decision/values. An agent MUST NOT be able to forge, alter or synthesize an Operator completion, and a page script MUST NOT bypass the completion operation to inject a result into the agent execution. Result delivery MUST be auditable and idempotent; a delivery failure MUST be recorded and MUST NOT be reported as a successful handoff.

---

## 3. Page Runtime and Operations

### 3.1 Runtime isolation

**JAH-RUN-001 — isolated browser context.** The Page Runtime MUST serve the Page Document only to the bound Operator's authenticated session and MUST execute the page in an isolated browser context that does NOT share the main web client's or chatbox's DOM, JavaScript globals, local storage, session storage or cookies with the page script. The response MUST enforce a restrictive Content Security Policy that permits only the page's own assets and the same-origin Page API, blocks external network origins by default, blocks framing by other origins and disables MIME sniffing. The page MUST NOT navigate the top-level window to another origin or open privileged web-client/chatbox routes.

**JAH-RUN-002 — no server-side execution.** Page creation, publication, serving and operation MUST NOT execute page content on the server, MUST NOT compile or load page code into the JVM, MUST NOT mutate the Registry, `ModelDef`, `FieldDef` or method layers, and MUST NOT evaluate page-supplied expressions with `safe_eval`, Python, script engines or dynamic class loading. All page behavior is client-side and all business effects occur only through Page Operations.

### 3.2 Operator authority

**JAH-EXEC-001 — operator identity and ACL.** Every Page Operation MUST execute in an `Env` whose uid is the bound `operator_id`, with that operator's model rights, field visibility, record rules, company context and session context (`lang`, `tz`, allowed companies). Page Operations MUST NOT run with `sudo()`, MUST NOT use the Creator's or agent role's ACL, MUST NOT inherit any elevated tool rights, and MUST NOT allow the page to set or override `uid`, `sudo` or another user's context. Attempts to do so MUST be rejected and audited. If the Operator later loses a right, subsequent Page Operations that require it MUST fail through the normal ACL path.

**JAH-EXEC-002 — allowed API surface.** A page MUST be able to perform the standard operations available to the Operator through the existing model API and business-action contracts: search/read/create/write/unlink, `search_read`, `search_count`, `read_group`, `name_search`, `name_create`, `onchange`, `default_get`, `fields_get`, model method invocation with keyword arguments, server actions and other business actions callable by the Operator, and attachment access permitted by the Operator's ACL. Request and response payloads MUST match the existing JSON-RPC/dataset contracts; the page MUST NOT introduce a parallel payload format or a parallel ORM surface.

**JAH-EXEC-003 — forbidden surfaces.** A Page Operation MUST NOT reach the `/admin` control surface, agent runtime tools, model-provider endpoints, agent-session/run/objective control endpoints, page-binding management endpoints that could alter the operator binding, token issuance or revocation endpoints, Registry or meta-model mutation endpoints, raw store/SQL access, server filesystem access or arbitrary outbound network access. The page MUST NOT mutate its own `operator_id`, state, token, result or Creator fields through model writes; the only allowed self-management operations are the Operator revoking their own page and submitting the completion operation. CSRF protection MUST apply to state-changing Page Operations; a page token in a URL MUST NOT by itself satisfy CSRF or operator authentication.

**JAH-EXEC-004 — transaction, validation and error parity.** Each Page Operation MUST obey the same transaction/undo/commit boundary, declarative and Python-equivalent constraints, compute settlement, onchange semantics, automation/webhook behavior and ACL error semantics as the equivalent existing RPC call. A failed operation MUST roll back its effects and return an explicit operator-safe error without stack traces, internal paths, SQL, hidden field names or secrets. Hostile parameters and oversized payloads MUST be rejected with bounded errors.

**JAH-EXEC-005 — validated completion.** Completion of a Handoff Page MUST be a server-side operation requiring a valid page token, an authenticated session whose uid equals the bound `operator_id`, a `published` page state and a payload validated against the page's declared result contract. Completion MUST be atomic with state transition to `completed`, result recording and result-delivery event creation; concurrent or duplicate completion attempts MUST result in exactly one recorded result, and later attempts MUST fail explicitly. The Operator MUST NOT be able to mark a page completed on behalf of another operator or to alter a recorded result.

---

## 4. Agent Generation Interface and Autonomous Execution

**JAH-GEN-001 — agent create/update/revoke authorization.** The system MUST expose deterministic agent-facing operations to create a page, publish a new version, update a page and revoke a page, through the existing agent tool/RPC authorization model. Creation MUST require an allowed agent capability and MUST determine the Operator from the current conversation/session's human owner by default; an explicit operator may be supplied only by an authorized actor (the operator themself or an authorized administrative/system path). Updates and revocation MUST be allowed only to the Creator agent session/run or an authorized administrative path; an unrelated user or agent MUST be rejected. All agent operations MUST be audited with Creator identity, Operator, page id and version.

**JAH-GEN-002 — immediate publish and bound delivery.** Creating a page with publication MUST make it servable and deliver its link to the bound Operator in the same logical operation, with no build, deployment, restart or manual registration step. The creation response to the agent MUST contain the page id, state, version and a delivery status; it MUST NOT contain a transferable link that bypasses JAH-DELIV-001. Publication and delivery MUST be atomic with respect to the page record: a page MUST NOT be marked published if the link could not be bound to its Operator, and a failed delivery MUST leave the page in a recorded non-served state or be explicitly reported as undelivered.

**JAH-GEN-003 — handoff integration with autonomous execution.** A Handoff Page MUST be attached to the owning agent session, run or objective at the human-in-the-loop checkpoint that triggered it, and the owning execution MUST remain paused at that checkpoint until a recorded Handoff Result or an explicit termination (revocation, expiry, cancellation) is delivered. Resuming autonomous execution MUST re-check the existing agent session/objective gates — approval/handoff state, role tool allowlist, caller ACL, generation pinning and neutralization — and MUST NOT treat page completion as approval beyond the specific recorded decision. Revocation, expiry or cancellation before completion MUST be reported to the owning execution as a non-completed termination and MUST NOT resume the flow as approved.

**JAH-REVOKE-001 — immediate revocation and expiry.** Revocation MUST take effect immediately for page serving, link resolution, subsequent Page Operations and completion. Expiry MUST be enforced by the server at request time using the page's expiry timestamp; an expired page MUST behave as revoked and MUST NOT be revived by clock changes, session reuse or cached content. Revocation and expiry MUST be audited, MUST notify the owning agent execution as a termination, and MUST preserve the page record and audit trail according to the retention policy.

---

## 5. Compatibility and Architectural Invariants

**JAH-COMPAT-001 — projection onto existing architecture.** Agent Handoff Pages MUST be implemented as a projection onto the existing `Registry`, `Env`, `AccessControl`, `Store`, HTTP/session, agent-runtime and web-client layers with no third-party dependency, no code generation, no dynamic proxies, no method-body serialization and no parallel persistence, audit, approval or handoff store. The page record MUST be a normal ORM model subject to the existing ACL and audit/transaction rules, and handoff completion MUST feed the existing agent session/objective/handoff state rather than a parallel state machine.

**JAH-COMPAT-002 — non-regression and chatbox-first scope.** Agent Handoff Page support MUST NOT change existing web-client routes, chatbox payloads, JSON-RPC payloads, session/token semantics, ACL behavior, existing page/attachment serving, agent session/objective semantics or default configurations. It MUST remain opt-in through the existing AI feature gates and MUST keep existing tests and addon behavior green. The chatbox is the delivery and continuation surface for handoff pages; existing web-client views and administrative/management surfaces remain available and are not replaced by this contract.

---

## 6. Security Boundaries

The following are normative consequences of the requirements above and MUST hold simultaneously:

- Agent output is untrusted data: a malicious Page Document can attempt XSS, token theft, CSRF, data exfiltration, UI redressing or privilege escalation; isolation (JAH-RUN-001), operator-scoped ACL (JAH-EXEC-001), forbidden surfaces (JAH-EXEC-003) and recipient verification (JAH-DELIV-001) are the controls, and content filtering alone MUST NOT be relied on for security.
- A Page Link is a capability for locating a page, not a bearer credential for the Operator's identity; forwarding it to a non-operator MUST NOT grant access.
- An agent MUST NOT be able to create a page for, or deliver a page to, a human other than the operator bound through the system's conversation/administrative path, and MUST NOT forge or bypass an Operator's completion result.
- A page MUST NOT be able to escalate beyond the bound Operator's current ACL, act after the Operator's session expires or the page is revoked, or resume autonomous execution as approved without a recorded Operator completion.

---

## 7. Requirement Index

| ID | Subject | Section |
| :--- | :--- | :--- |
| `JAH-PAGE-001` | Persisted `ai.agent.handoff_page` record and required metadata | §1.1 |
| `JAH-PAGE-002` | Untrusted client-side Page Document; no server execution | §1.1 |
| `JAH-PAGE-003` | Bounded document validation and hostile input | §1.1 |
| `JAH-PAGE-004` | Lifecycle states (`draft`/`published`/`completed`/`revoked`/`expired`) and transitions | §1.2 |
| `JAH-PAGE-005` | Immutable page versions; latest published resolution; completion version | §1.2 |
| `JAH-PAGE-006` | Durable append-only audit and retention | §1.3 |
| `JAH-BIND-001` | Mandatory single immutable Operator binding | §2.1 |
| `JAH-BIND-002` | Missing/inactive Operator denial | §2.1 |
| `JAH-LINK-001` | Page token plus authenticated bound-Operator session | §2.2 |
| `JAH-LINK-002` | Link leakage protection and forwarding denial | §2.2 |
| `JAH-DELIV-001` | System-mediated recipient verification | §2.3 |
| `JAH-DELIV-002` | No agent-chosen recipient or misdelivery | §2.3 |
| `JAH-DELIV-003` | Immutable result return to owning agent execution | §2.3 |
| `JAH-RUN-001` | Isolated browser context and CSP | §3.1 |
| `JAH-RUN-002` | No server-side page execution | §3.1 |
| `JAH-EXEC-001` | Operator `Env`, ACL and context | §3.2 |
| `JAH-EXEC-002` | Allowed existing API/business-action surface | §3.2 |
| `JAH-EXEC-003` | Forbidden surfaces, anti-escalation and CSRF | §3.2 |
| `JAH-EXEC-004` | Transaction, validation and error parity | §3.2 |
| `JAH-EXEC-005` | Server-validated atomic completion | §3.2 |
| `JAH-GEN-001` | Agent create/update/revoke authorization | §4 |
| `JAH-GEN-002` | Immediate publish and bound delivery | §4 |
| `JAH-GEN-003` | Handoff checkpoint integration and resume gates | §4 |
| `JAH-REVOKE-001` | Immediate revocation/expiry and termination notification | §4 |
| `JAH-COMPAT-001` | Projection onto existing architecture | §5 |
| `JAH-COMPAT-002` | Non-regression and chatbox-first scope | §5 |
