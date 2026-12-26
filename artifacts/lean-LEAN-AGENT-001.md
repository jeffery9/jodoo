# LEAN-AGENT-001: Safety proof for autonomous agent-user business execution

- Source revision: `d66caa0033b8e3bb62f22ec7778182a4d759b7c1`
- Lean: 4.37.1 (`6be762c4573d467cf3159beda61a8e74cc269a36`, arm64-apple-darwin24.6.0)
- Lake: 5.0.0-src+6be762c
- Mathlib: none (Std/Init only)
- Build command: `cd artifacts && lake env lean lean-LEAN-AGENT-001.lean`
- Exit code: 0; stderr: empty; stdout: 25 `#print axioms` lines below
- Invariant registry: `artifacts/invariants.yaml` (INV-AGENT-001..009, approved by Jeffery)
- Assumptions: each model premise is an explicit hypothesis; production truth is NOT established here.

## Scope and formal boundary

The model is a pure snapshot/transition model over `Session`, `Budget`, `Limits`, `Acl`, `ToolKind`, and `List Key`. `Prop` predicates state safety properties; they are not executable code and do not prove that the R46-R49 Java implementation satisfies them. R46-R49 are Open roadmap items; R21 is the only shipped agent runtime.

Out of scope: liveness (eventual goal attainment / eventual human escalation), concurrent interleaving and crash recovery (require TLA+/TLC; `tlc` unavailable), and production Java conformance (require implementation-conformance tests).

## Assumption table

| Assumption | Statement | Holds in production | Owner | Detection |
|---|---|---|---|---|
| ASSUME-AGENT-001 | `Acl` is total and every business tool call is gated by it | to be confirmed (R47/R49 Open) | Jeffery | ACL tool-gate audit |
| ASSUME-AGENT-002 | lease epoch is unique per session and monotonic | to be confirmed (R46 Open) | Jeffery | lease fencing test |
| ASSUME-AGENT-003 | step increments each counter by at most 1, keeps contextChars, limits immutable | to be confirmed (R46/R49 Open) | Jeffery | counter assertion tests |
| ASSUME-AGENT-004 | generation mismatch forces `paused`/`awaiting_human` before every step | to be confirmed (R46 Open) | Jeffery | generation gate BDD |
| ASSUME-AGENT-005 | dedup keys unique and checked in the business transaction | to be confirmed (R47/R49 Open) | Jeffery | DB constraint + duplicate-delivery test |
| ASSUME-AGENT-006 | event order `base.automation -> WebhookEventSource -> AgentTriggerListener` with skip flags | to be confirmed (R49 Open) | Jeffery | self-trigger BDD |
| ASSUME-AGENT-007 | session/transcript commit independently of business Env | to be confirmed (R46 breaking change) | Jeffery | rollback BDD |
| ASSUME-AGENT-008 | `completionAsserted` derives from rules/evidence, not model text | to be confirmed (R48 Open) | Jeffery | completion-assertion BDD |
| ASSUME-AGENT-009 | tool purity classification is sound; sandbox aborts on non-pure tools | to be confirmed (R48 Open) | Jeffery | purity registry audit |

## Theorem -> INV mapping

| INV | Discharged formal proposition | Theorems |
|---|---|---|
| INV-AGENT-001 | `EffectiveAcl acl s r -> acl s.uid r`; delegation gives `acl d r` | `agent_acl_self`, `agent_acl_delegation` |
| INV-AGENT-002 | `driverEpoch < leaseEpoch -> not CanAdvanceBusiness s`; epoch uniqueness | `stale_driver_cannot_advance`, `lease_epoch_unique` |
| INV-AGENT-003 | `not withinBudget -> not CanAdvanceBusiness s`; bounded step preserves limit; monotone step | `over_budget_cannot_advance`, `budget_bounds_iterations`, `budget_monotone_step`, `budget_step_preserves_limit` |
| INV-AGENT-004 | generation mismatch blocks advance and forces `paused`/`awaiting_human` | `generation_mismatch_cannot_advance`, `generation_gate` |
| INV-AGENT-005 | `NoDuplicate` preserved by `uniqueInsert`; idempotent reinsertion; count <= 1 | `uniqueInsert_preserves`, `dedup_at_most_one_job`, `uniqueInsert_idempotent` |
| INV-AGENT-006 | `skipAgentTrigger` keeps depth stable; depth/limit bound blocks advance | `self_trigger_depth_stable`, `trigger_depth_exceeded_cannot_advance`, `trigger_step_blocks_at_max_depth`, `trigger_chain_bounded` |
| INV-AGENT-007 | failure states are non-running; `FailTransition` never `running` and preserves transcript | `failure_not_running`, `failure_preserves_transcript`, `failure_transition_never_running` |
| INV-AGENT-008 | `modelSaysDone = true` and `completionAsserted != true` imply `state != done` | `model_text_not_completion` |
| INV-AGENT-009 | sandbox rejects `serverAction`/`businessWrite`/`contributed`; `SandboxExec` preserves state and transcript | `sandbox_rejects_server_action`, `sandbox_rejects_contributed_tool`, `sandbox_no_persistent_change`, `sandbox_never_business_write` |

## Trust audit

No `sorry`, `admit`, `unsafe`, or custom `axiom` in `artifacts/lean-LEAN-AGENT-001.lean`. `#print axioms` printed only standard Lean axioms: none, `[propext]`, `[Classical.choice]`, or `[propext, Classical.choice, Quot.sound]`. Decision: TRUSTED for the pure model; approval owner: Jeffery.

```text
'agent_acl_self' does not depend on any axioms
'agent_acl_delegation' does not depend on any axioms
'stale_driver_cannot_advance' does not depend on any axioms
'lease_epoch_unique' does not depend on any axioms
'over_budget_cannot_advance' does not depend on any axioms
'budget_bounds_iterations' does not depend on any axioms
'budget_monotone_step' does not depend on any axioms
'budget_step_preserves_limit' does not depend on any axioms
'generation_mismatch_cannot_advance' does not depend on any axioms
'generation_gate' does not depend on any axioms
'uniqueInsert_preserves' depends on axioms: [propext, Classical.choice, Quot.sound]
'dedup_at_most_one_job' depends on axioms: [propext, Classical.choice, Quot.sound]
'uniqueInsert_idempotent' depends on axioms: [propext, Classical.choice, Quot.sound]
'self_trigger_depth_stable' depends on axioms: [propext]
'trigger_depth_exceeded_cannot_advance' does not depend on any axioms
'trigger_step_blocks_at_max_depth' depends on axioms: [propext]
'trigger_chain_bounded' does not depend on any axioms
'failure_not_running' does not depend on any axioms
'failure_preserves_transcript' does not depend on any axioms
'failure_transition_never_running' depends on axioms: [propext]
'model_text_not_completion' does not depend on any axioms
'sandbox_rejects_server_action' depends on axioms: [propext, Classical.choice]
'sandbox_rejects_contributed_tool' depends on axioms: [propext, Classical.choice]
'sandbox_no_persistent_change' does not depend on any axioms
'sandbox_never_business_write' depends on axioms: [propext, Classical.choice]
```

## Structured return

```json
{
  "skill": "lean-verification",
  "revision": "d66caa0033b8e3bb62f22ec7778182a4d759b7c1",
  "status": "PARTIAL",
  "artifacts": ["artifacts/invariants.yaml", "artifacts/lakefile.lean", "artifacts/lean-LEAN-AGENT-001.lean", "artifacts/lean-LEAN-AGENT-001.md"],
  "ids_created": ["LEAN-AGENT-001", "EVID-LEAN-AGENT-001"],
  "checks": [
    {"id": "CHK-AXIOMS", "status": "PASS", "evidence": "25 #print axioms lines; no custom axioms, no sorry/admit/unsafe"},
    {"id": "CHK-MAPPING", "status": "PARTIAL", "evidence": "all 9 approved INV-AGENT-* mapped to pure model theorems; production conformance pending"},
    {"id": "CHK-BUILD", "status": "PASS", "evidence": "pinned Lean 4.37.1 / Lake 5.0.0-src+6be762c, exit 0"}
  ],
  "failures": [],
  "unverified": [
    "the theorems do not prove production Java code correct",
    "all 9 ASSUME-AGENT-* production truths (R46-R49 are Open)",
    "liveness, concurrency interleavings and crash recovery (tlc unavailable)"
  ],
  "assurance_level": "A2-model-checked; formal definitions only, not production code",
  "next": ["tla-verification", "implementation-conformance", "tdd-property-testing"]
}
```
