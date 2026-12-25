# Company-to-Company B2B Federation (Concept)

> **Status**: Draft concept, intentionally kept outside `docs/ROADMAP.md`. It is not an
> implemented or verified capability and is not a committed roadmap recommendation.
> Promote it to roadmap items only after the open questions in §10 are settled and a
> single end-to-end contract loop has been prototyped under the existing test gates.

## 1. Premise

Each running jodoo database is an independent instance representing one **company entity**
conducting its own business activities. A federation is a network of such company-owned
databases that autonomously exchange business documents and commitments, with each
company's built-in AI agent acting strictly on behalf of its own company.

The goal is an **autonomously operating supply chain network**, not a distributed
database cluster and not a shared multi-tenant ERP:

- Multiple companies do **not** share one `Store`, one transaction, or one `Registry`.
- No company can write records inside another company's database.
- Coordination happens through explicit, verifiable business documents.

```
Company A (db_a, res.company A)              Company B (db_b, res.company B)
  own Store / Env / R10 transaction            own Store / Env / R10 transaction
  own ACL / masking / neutralization           own ACL / masking / neutralization
  own AgentLoop (procurement role)             own AgentLoop (sales role)
  purchase.order ──── propose / PO ───────────▶ sale.order
  stock.picking  ◀──── ASN / receipt ─────────  stock.picking
  account.move   ◀──── invoice / bill ────────  account.move
  ir.message.delivery + ai_agent_run           ir.message.delivery + ai_agent_run
        (independent ledgers and evidence chains)
```

## 2. Sovereignty Boundaries

| Boundary | Meaning in the federation |
| :--- | :--- |
| Database = company | `DatabaseManager` (R20) + `dbfilter` select which company's instance answers a request; one DB per participating company is the recommended topology. |
| Local transaction authority | R10 `Store.Tx` / `SELECT ... FOR UPDATE` / `Env` undo are authoritative only inside one company DB. Cross-company work never uses 2PC. |
| Local access control | R18 company scope, R22 model/field/record ACL and R35 masking apply to every inbound payload under a mapped local identity; no implicit `sudo()`. |
| Local audit | Every outbound and inbound document, agent decision and human approval is persisted in that company's own `Env` (`ir.message.delivery`, `ai_agent_run`, `mail.message`). |
| Kill switch | R34 `database.is_neutralized` lets any company suspend all external federation I/O and agent egress without stopping its internal business. |

## 3. Existing Building Blocks

The federation is built on already-verified mechanisms; no new runtime paradigm is needed.

| Capability | Existing mechanism | Federation role |
| :--- | :--- | :--- |
| Company identity & routing | `DatabaseManager`, `CompanyService` (R18, R20) | Resolve which company's DB and `company_id` owns an inbound/outbound document |
| Typed, ACL-bound tools | `ToolRegistry`, `AgentLoop`, `AgentService` (R21) | Company-scoped agent execution with bounded iterations and persisted transcript |
| Channel-neutral messaging | `MessageEnvelope`, `MessageChannel`, `MessageService`, `InboundRouter` (R33) | Envelope, idempotency, bounded retry/backoff, multi-channel fan-out, delivery audit |
| Neutralization choke point | `Neutralization` (R34) | Single gate disabling every external-federation boundary in test/neutralized DBs |
| Secrets & masking | R31 secret resolution, R35 `MaskingService` | Peer key material and outbound commercial-term filtering |
| Local realtime & chatter | `BusService` (R30), `mail.thread` (R26) | Surface counterparty document events to company users |
| Human approval | `TransientModel` (R17), Select -> Act UX | Gate high-risk commitments before an agent sends them |
| Deterministic policy actions | `ServerActionService` / `ServerActionLanguage` (R29, R38) | Validate and execute company-local decision rules without dynamic code |
| Transactional outbox | R10 `Store.Tx`, `JobQueue` (R31) | Persist outbound documents in the same DB transaction as the local business record |

## 4. Architecture

```
+-------------------------------------------------------------------+
| Company-local layer (unchanged)                                   |
|   Env -> Registry -> ACL -> Domain -> Store.Tx -> Undo/Commit       |
|   AgentLoop + ToolRegistry (caller Env only)                        |
|   mail.thread / bus / ir.message.delivery / ai_agent_run            |
+-------------------------------------------------------------------+
                                |
+-------------------------------------------------------------------+
| Federation layer (new, jodoo.core.federation + addons/supply_fed)  |
|   CompanyIdentity (db name + res.company UUID + key version)        |
|   CompanyLink (local res.partner <-> remote company)                |
|   CapabilityContract (advertised models, actions, policies)         |
|   Outbox (same-tx) -> PeerChannel (R33 MessageChannel) -> Inbound   |
|   InboundIdempotency (node_id, message_id) + DocumentMapper         |
|   CommitmentStateMachine + Compensation + Reconciliation            |
+-------------------------------------------------------------------+
                                |
+-------------------------------------------------------------------+
| Transport (opt-in, pure JDK)                                      |
|   Loopback/scripted (default in tests) | HTTP + HMAC-SHA256 peer    |
|   R34 Neutralization gates every send, poll and ingest              |
+-------------------------------------------------------------------+
```

## 5. Identity and Trust

- **Company identity**: `(node_id, company_uuid, key_version)`. `node_id` reuses the
  `RegistrySyncConfig` identifier pattern; `company_uuid` is the durable identity of the
  `res.company` entity; keys are resolved through R31 secret resolution and rotated by
  key version.
- **Partner mapping**: a remote company is represented locally as a `res.partner` record
  linked by `supply.company_link(partner_id, remote_company_uuid, remote_node_id,
  capabilities)`, so supply-chain relationships stay Odoo-native.
- **Allowlist first**: static peer directories with explicit permitted document kinds and
  capability contracts. Capability discovery/gossip is a later SPI, never broadcast by
  default.
- **Untrusted payload**: every inbound message is data only. No `safe_eval`, no dynamic
  class loading, no raw ORM operation names accepted from a peer; message size, nesting
  depth and field counts are bounded.

## 6. Document and Commitment Exchange

The unit of exchange is a **business document/covenant**, not a table row. A purchase
order issued by Company A corresponds to a sale order in Company B, correlated by a
stable `correlationId` and reconciled by both ledgers independently.

Envelope extensions (in `MessageEnvelope.metadata`, all bounded and validated):

| Field | Meaning |
| :--- | :--- |
| `kind` | `peer.document`, `peer.commitment`, `peer.ack`, `peer.reconciliation`, `peer.dispute` |
| `source_company_uuid` / `target_company_uuid` | Sovereign identities of sender and addressee |
| `document_model` / `document_uid` | Local semantic document type and globally unique document id |
| `correlation_id` | Links counterparty documents (PO <-> SO, ASN <-> receipt) |
| `revision` | Monotonic per-document revision for ordering and conflict detection |
| `base_revision` / `expected_revision` | Version a change request is based on and the optimistic lock required before applying it |
| `change_diff` / `reason_code` | Bounded field-level before/after diff and why the change was requested |
| `state` | Commitment state-machine transition |

Commitment state machine:

```
PROPOSED -> ACCEPTED -> RESERVED -> FULFILLED -> RECONCILED
     |          |          |           |
     +----------+----------+-----------+--> REJECTED / DISPUTED / COMPENSATED
```

- Every transition is an idempotent message keyed by `(source_company_uuid,
  message_id)` and carries `correlation_id` + `revision`.
- **Single-writer ownership**: the owning company is the sole writer of its stock,
  capacity and ledger. Remote companies send `reserve` requests (idempotent, TTL-bounded)
  instead of writing remote inventory.
- **Compensation is business-level**: release a reservation, cancel a PO, issue a credit
  note or return shipment. It is never a database rollback across companies.
- **Reconciliation** compares both companies' document states and records differences as
  `peer.dispute` / `supply.reconciliation` items for agent or human resolution.

### 6.1 Document amendments and order changes

Order changes are the normal exception path in a supply chain, not an anomaly to hide
behind silent overwrites. A confirmed purchase order may change quantity, price, delivery
date or ship-to address, or be partially/fully cancelled after the counterparty has
accepted or reserved against it.

**Immutable versions, explicit amendments.** Each document revision is an immutable
version snapshot owned by its issuing company. An amendment is a new
`peer.change_request` message correlated to `(correlation_id, base_revision)` with a
bounded field-level diff (`field`, `old_value`, `new_value`), a `reason_code` and an
`expected_revision`. The counterparty never edits a remote document in place: it evaluates
the request locally under its own ACL, masking, pricing, credit and capacity rules, then
returns `peer.change_ack` carrying `accepted`, `rejected` or `countered`.

```
v1 PO (ACCEPTED / RESERVED) -- peer.change_request(base_revision=1, diff) --> v2 proposal
        ^                                                                        |
        |                 peer.change_ack(accepted | rejected | countered)       v
        +-----------------------------------------------------------------------+
                  v2 PO (rev=2) or v1 preserved + dispute/reconciliation
```

**State gates before acceptance:**

- `PROPOSED` / `ACCEPTED`: a revision bump is sufficient when local policy checks pass;
  the supplier re-evaluates reservation and price validity before confirming.
- `RESERVED` / `FULFILLED`: an amendment that reduces quantity, moves the delivery date
  or cancels requires business compensation first (release reservation, return shipment,
  credit note) and an explicit human approval step; it is never applied as a silent
  field write.
- `RECONCILED` / `COMPENSATED` / `DISPUTED`: terminal for amendments; issue a new
  document instead of mutating history.

**Concurrency and out-of-order changes:**

- `expected_revision` is an optimistic lock on the sender's own document; a stale request
  is rejected with `revision_conflict` carrying the current revision.
- Concurrent amendments from both companies on the same `base_revision` are never merged
  automatically. A deterministic ordering key (lower `source_company_uuid`) selects which
  request is evaluated first for fairness only, never for authority; the other receives
  `peer.change_ack(rejected, reason=concurrent_change)` and a `peer.dispute` item.
  Single-writer ownership stays intact.
- Idempotency is keyed by `(source_company_uuid, message_id)`; replay returns the prior
  receipt without re-applying a revision bump. Diffs are bounded in field count, nesting
  depth and value size.

**Exception classes and resolution:**

| Class | Trigger | Resolution |
| :--- | :--- | :--- |
| `change_request` | Legitimate revision of an accepted or reserved document | Versioned diff + ack; compensate before applying |
| `change_rejected` | Local policy, price, credit, capacity or ACL refusal | Keep prior version; persist rejection receipt |
| `counter_proposal` | Counterparty accepts the intent under different terms | New `peer.propose` with its own revision |
| `revision_conflict` | Stale or concurrent amendment | Reject with current revision; reconcile or dispute |
| `state_incompatible` | Amendment arrives after fulfilment or reconciliation | Business compensation or a new document |
| `transport_timeout` | No `peer.ack` within the bounded window | Query `peer.document_status`; never re-apply blindly |
| `compliance_denied` | R22 ACL/record rule, R35 masking or R34 neutralization | Quarantine or drop inbound; audit in local DB |

Every version snapshot, field-level diff, approval and receipt is persisted in each
company's own `Env` so both ledgers can reconstruct the negotiation without trusting
the counterparty's account.

## 7. Company Agent Protocol

Agents are **company employees**, not network-wide supervisors.

### 7.1 Autonomous role

An agent is a company employee acting under a delegated mandate, not a network-wide
supervisor. Its autonomy is the ability to sense, propose, decide within budget and
recover from exceptions on behalf of its own company, without crossing the company's
sovereignty boundary.

| Autonomous duty | What the agent does | Boundary |
| :--- | :--- | :--- |
| Sense and interpret | Read its own company's `Env` (orders, stock, commitments, reconciliation items); translate counterparty proposals, changes and disputes into bounded `peer.propose` / `peer.change_request` payloads | Local read only; model output is untrusted data |
| Propose and negotiate | Issue and answer proposals, amendments and counter-proposals through the allowlisted `ToolRegistry` tools in §7.2 | No cross-company `create` / `write` / `unlink`; cannot advance the counterparty's state machine |
| Local execution | Invoke deterministic `ServerAction` / `Env` transactions to create purchase orders, reserve stock or schedule replenishment within policy budgets | R18 company scope, R22 ACL/record rules, R35 masking, R34 neutralization; no `sudo()` elevation |
| Exception and recovery | Classify `revision_conflict`, `transport_timeout`, `peer.dispute` and reconciliation differences; poll `peer.document_status`, propose compensation or escalate to a human | Never speculatively re-apply a business state change or amendment |

```
Company A Env (own DB, own Store.Tx, own AgentLoop)
  observed state + policy budget + immutable revision ledger
        |
        +--> local deterministic action (ServerAction / Env tx)
        +--> outbox (same tx) --> peer.propose / peer.propose_change
                                       |
                                       v
                         Company B: own ACL / policy / approval
                                       |
        <--- peer.change_ack / peer.document_status / peer.dispute
```

**Non-delegable invariants.** Sovereignty, commitment, ledger and compensation belong
to the company and its deterministic state machine, never to the model:

- Single-writer ownership stays intact; an agent may only propose changes to documents
  its company owns and request changes on counterparty documents.
- No `safe_eval`, no dynamic class loading and no arbitrary ORM operation names derived
  from model output; iteration, timeout, turn, message-size and diff-field budgets are
  bounded (R21).
- High-risk transitions require the `TransientModel` human approval gate before the
  outbound message is written to the outbox.
- Every decision, approval, proposal and receipt is persisted in `ai_agent_run`,
  `ir.message.delivery` and `mail.message` for replay and non-repudiation.

### 7.2 Protocol and hard boundaries

- An agent runs on its own company's `Env` only, under a declared role
  (`procurement`, `sales`, `logistics`, `finance`) and a policy budget (spend cap,
  allowed document kinds, approval threshold, iteration/timeout limits from R21).
- Federation tools added to `ToolRegistry` are limited to contract-safe operations:
  `peer.capabilities`, `peer.document_status`, `peer.propose`, `peer.respond`,
  `peer.propose_change`, `peer.respond_change`, `peer.reconcile`. **No cross-company
  `create` / `write` / `unlink` tools.**
- Agent-to-agent negotiation is structured: `intent + constraints + evidence + proposal`,
  bounded turns, deterministic schema/ACL/policy validation on both sides. Model output
  remains untrusted data (R21 invariant). A counterparty answer of `countered` starts a
  new bounded negotiation turn rather than a silent update.
- High-risk transitions (committing a PO, changing a reserved or fulfilled order,
  releasing reserved stock, issuing a credit note) require an explicit human approval
  step through a `TransientModel` wizard before the outbound message is written to the
  outbox.
- Transcript, proposal, approval and delivery receipt are all persisted for
  non-repudiation in each company's own database.

### 7.3 Autonomy levels

| Level | Delegated authority | Typical actions |
| :--- | :--- | :--- |
| L1 Read-only advice | All outbound messages require human approval | Draft proposals, anomaly summaries, reconciliation findings |
| L2 Bounded auto-handling | Auto-execute low-risk actions inside policy budgets | `peer.document_status`, small quantity/date changes, idempotent replay, advisory reconciliation |
| L3 Bounded negotiation | Auto-negotiate with a turn cap; committing still requires human signature | `peer.propose` / `peer.propose_change` / `peer.respond_change`, counter-proposals, compensation proposals |
| L4 Cross-company autonomous write | **Forbidden** | Any remote `create` / `write` / `unlink`, 2PC or remote state-machine advancement |

The level is a per-company policy setting scoped by role (`procurement`, `sales`,
`logistics`, `finance`) and document kind; R34 neutralization disables it along with all
external federation I/O, and R22 ACL still gates every local action. Exact auto-approval
thresholds are resolved by §10 questions 3 and 7.

## 8. Reliability and Evidence

- **Outbox**: the outbound document is inserted in the same local `Env` transaction as
  the business record; a worker publishes it after commit. This eliminates dual-write
  inconsistency between local state and network I/O.
- **Idempotency and dedup**: unique `(source_company_uuid, message_id)` on inbound;
  replays return the prior receipt without re-executing state transitions.
- **Retry and backoff**: R33 `MessageService` bounded retry/backoff with per-document
  receipts (`queued` / `sent` / `delivered` / `failed` / `received`) and
  `ir.message.delivery` audit.
- **Delivery acknowledgements**: `peer.ack` is a separate message; absence of an ack
  triggers `peer.document_status` polling and reconciliation, not speculative
  re-application of a business state change or an amendment.
- **Partition behavior**: each company continues local operations; queued outbound
  documents and change requests remain in its outbox; on reconnect, idempotent replay,
  current-revision checks and reconciliation converge both ledgers without a distributed
  lock.

## 9. Security and Governance

- R34 neutralization disables outbound publish, inbound ingest and agent egress for the
  whole company DB; `sudo()` cannot bypass it.
- R35 masking and field protection determine which commercial terms may leave a company;
  protected fields are never serialized into peer envelopes.
- Inbound messages are authorized against a mapped local user/company identity through
  R22 ACL and record rules, including `allowed_company_ids`.
- HMAC-SHA256 signatures with timestamp/nonce replay protection, peer allowlist, rate
  limits and bounded payload sizes; key rotation by version via R31.
- Default-off transport: tests use scripted channels or loopback only; no production
  endpoint is contacted by `./run-tests.sh`.

## 10. Open Questions Before Roadmap Promotion

1. **One company per DB**: should network participation require a single `res.company`
   per DB, or should multi-company DBs advertise multiple `company_uuid` identities with
   explicit routing? Single-company DBs are the simpler first target.
2. **Document ontology**: which first supply-chain document pair is the minimal closed
   loop (purchase order <-> sale order, or stock transfer <-> receipt)?
3. **Approval policy**: which agent-initiated transitions are auto-approved under a spend
   cap, and which always require a human signature?
4. **Discovery**: static peer allowlist only, or a signed capability advertisement
   protocol in a later phase?
5. **Dispute handling**: is reconciliation advisory (recorded for humans) or does it
   trigger bounded agent-to-agent renegotiation?
6. **Deployment**: what identity/key provisioning process binds a live DB to a legal
   company without operator-managed shared secrets?
7. **Change authority**: which amendment kinds (quantity, price, date, address,
   cancellation) are auto-approved under policy budgets, and which always require a human
   signature or business compensation before acceptance?

Once these are answered and a single contract loop (including at least one
`peer.change_request` / `peer.change_ack` round trip) is proven end-to-end with Gherkin
scenarios and Java BDD cases inside `./run-tests.sh`, propose R40-R43 as roadmap items:

- **R40** Company identity, peer channel, transactional outbox, inbound idempotency.
- **R41** Supply-chain document state machine, immutable revisions, amendment and order
  change handling, reservation, compensation, reconciliation and dispute resolution.
- **R42** Company-scoped agent negotiation protocol with policy and approval gates.
- **R43** Discovery, partition recovery, `/admin` observability, real HMAC transport.
