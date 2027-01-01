# LEAN-CC-001: Formal safety proof for `credit_control` evaluation

- Source revision: `799b7ca1701266e7f7a30fb9b95e607be0d4d6d4` (with working-tree hardening described below)
- Lean: 4.37.1 (`6be762c4573d467cf3159beda61a8e74cc269a36`, arm64-apple-darwin24.6.0)
- Lake: 5.0.0-src+6be762c
- Mathlib: none (Std/Init only)
- Build command: `cd artifacts && lake env lean lean-LEAN-CC-001.lean`
- Exit code: 0; stderr: empty; stdout: 25 `#print axioms` lines below
- Invariant registry: `artifacts/invariants-credit-control.yaml` (INV-CC-001..007)
- Assumptions: each model premise is an explicit hypothesis/definition; production truth is NOT established by this proof alone.

## Scope and formal boundary

The model is a pure snapshot model over `Policy`, `Facts`, `OrderLine`, `List OrderLine`, and `List (Option Nat × Policy)`. Monetary amounts are exact integer cents (`Int`); all arithmetic uses `Int`, `max`, `+`, `-`, and linear inequalities discharged by `omega` plus `Int.mul_nonneg` / `Int.mul_le_mul_of_nonneg_right` for line products. `evaluate` packages the same numeric core, three blocking gates, gate states, decision state precedence, `allowed`, and `hasReason` as `CreditControlService.evaluate`. No `sorry`, `admit`, `unsafe`, or custom `axiom` is used; no mathlib-only tactics are used.

Out of scope: production Java conformance (requires `implementation-conformance` + BDD, partially discharged below), concurrency/interleavings and crash recovery (require TLA+/TLC; `tlc` unavailable), liveness, currency conversion/BigDecimal rounding error bounds, `LocalDate.now()` clock behavior, and multi-company pooling.

## Specification refinement discovered by the proof

The first draft of `pass_implies_all_gates_pass` claimed `overdueState = .none` on `state = .pass`. The proof exposed a counterexample: `overdue > 0` with `overdue_action = "allow"` yields `overdue_state = "allow"` and `state = "pass"`, matching `docs/CREDIT-CONTROL-SPEC.md` §4.10 and `CreditControlBddTest.overdueAllowPermitsDeliveryAndInvoicing`. The theorem was corrected to `overdueState = .none ∨ overdueState = .allow`, i.e. `pass` forbids only `warn` and `block`.

## Assumption table

| Assumption | Statement | Holds in production | Owner | Detection |
|---|---|---|---|---|
| ASSUME-CC-DECIMAL | Amounts are exact decimals, modelled as integer cents; `DecimalMath` uses BigDecimal HALF_UP | confirmed | Jeffery | `DecimalMath` + `AccountModels.roundMoney` |
| ASSUME-CC-ROUND | Rounding is monotone and applied once to the secured total; no float accumulation | confirmed | Jeffery | `roundMoney` BDD scenarios |
| ASSUME-CC-EVAL-PURE | `CreditControlService.evaluate` is a pure snapshot over posted facts and line fulfillment | confirmed | Jeffery | `CreditControlService.evaluate` has no writes |
| ASSUME-CC-STATE-ENUM | Policy enums are restricted to declared selections; `overdue_amount = 0` iff no overdue receivable | confirmed | Jeffery | `CreditControlPolicy._check_policy` |
| ASSUME-CC-LINE-VALID | Every line has finite positive `quantity`, finite non-negative `price_unit`, finite `qty_delivered ∈ [0, quantity]` | confirmed after hardening | Jeffery | `SaleOrderLine._check_line`, `SaleOrderLineCreditControl._check_fulfillment`, hostile-line BDD |
| ASSUME-CC-OPEN-EXPOSURE | `open_orders` is the exact sum of continuing line exposures in company currency and includes the evaluated order | confirmed | Jeffery | `CreditControlService.openOrders` BDD |
| ASSUME-CC-UNIQUE-POLICY | At most one active policy per `(company_id, partner_id)` | confirmed | Jeffery | `CreditControlPolicy._check_unique_active` |

## Theorem → INV mapping

| INV | Discharged formal proposition | Theorems |
|---|---|---|
| INV-CC-001 | `shortfall = 0 → 0 ≤ projectedBalance` | `shortfall_zero_implies_projected_nonneg`, `balanceGapOf_nonneg`, `availableCreditOf_nonneg`, `shortfallOf_nonneg`, `requiredAmountOf_nonneg`, `base_eval`, `aux_nonneg` |
| INV-CC-002 | `allowed = true ↔ ¬blocked`; `hasReason = true ↔ blocked`; blocked ⇒ state is neither `pass` nor `warn` | `allowed_iff_gates`, `blocked_iff_reason`, `decisionState_blocked_not_pass_or_warn`, `blocked_implies_reason_and_not_pass` |
| INV-CC-003 | `state = pass` ⇒ all gates non-blocking and overdue ∈ {none, allow}; `overdueBlocked` ⇒ overdue > 0 and action = block | `pass_implies_all_gates_pass`, `overdueBlocked_implies_overdue_and_action` |
| INV-CC-004 | Greater secured amount ⇒ weakly smaller shortfall and larger projected balance; `allowed` preserved | `securedAmountOf_nonneg`, `secured_monotone_reduces_shortfall`, `payment_preserves_allowed` |
| INV-CC-005 | Line open amount non-negative, ≤ line total, monotone in delivered quantity; list closure | `lineOpenAmount_nonneg`, `lineOpenAmount_le_total`, `lineOpenAmount_mono_delivered`, `linesOpenAmount_nonneg`, `linesOpenAmount_le_total` |
| INV-CC-006 | Greater open orders ⇒ weakly smaller credit balance and larger balance gap / required amount | `openOrders_monotone_required` |
| INV-CC-007 | Exact active policy beats fallback; fallback only when no exact; first exact wins | `resolvePolicy_exact_beats_fallback`, `resolvePolicy_fallback_when_no_exact`, `resolvePolicy_first_exact_wins` |

## Implementation conformance and defects fixed

Every numeric definition in the Lean model has a line-by-line counterpart in `CreditControlService.evaluate` (`creditBalanceOf`, `balanceGapOf`, `availableCreditOf`, `securedAmountOf`, `requiredAmountOf`, `projectedBalanceOf`, `shortfallOf`, `overdueStateOf`, `prepaymentStateOf`, `balanceStateOf`), `decisionState` mirrors the Java `if/else` precedence, `evaluate.allowed` mirrors `!prepaymentBlocking && !balanceBlocking && !overdueBlocking`, and `resolvePolicy` mirrors `CreditControlService.resolvePolicy`.

Two precondition gaps were found in production validation and fixed (with red/green BDD regressions):

1. `addons/sale/models/SaleOrderLine.java`: `_check_line` accepted `Double.NaN` and `±Infinity` for `quantity` and `price_unit` because `NaN <= 0` and `NaN < 0` are false. Such lines violated ASSUME-CC-LINE-VALID / `ValidFacts` and would propagate non-finite values into `DecimalMath`. Now rejects null or non-finite values explicitly. Regression: `SaleAccountingBddTest.nonFiniteLineQuantityAndPriceAreRejected`, `sale_accounting.feature`.
2. `addons/credit_control/models/SaleOrderLineCreditControl.java`: `_check_fulfillment` read `quantity` and coerced it to `double` without checking finiteness or positivity before comparing `delivered > orderedQty`. Now fails closed when ordered quantity is non-finite or non-positive (defense in depth for ASSUME-CC-LINE-VALID). Regression: `CreditControlBddTest.hostileLineAmountsCannotCorruptCreditEvaluation`, `credit_control.feature`.

The `no policy` branch (`policy == null` → `state = "pass"`, `allowed = true`) is explicitly outside the `Policy`-parameterized model; it is covered by `CreditControlBddTest` scenario 7 (`CC-001`, `CC-008`).

## Trust audit

No `sorry`, `admit`, `unsafe`, or custom `axiom` in `artifacts/lean-LEAN-CC-001.lean`. `#print axioms` printed only standard Lean axioms: none, `[propext]`, or `[propext, Classical.choice, Quot.sound]`. Decision: TRUSTED for the pure model; approval owner: Jeffery.

```text
'balanceGapOf_nonneg' depends on axioms: [propext, Classical.choice, Quot.sound]
'availableCreditOf_nonneg' depends on axioms: [propext, Classical.choice, Quot.sound]
'shortfallOf_nonneg' depends on axioms: [propext, Classical.choice, Quot.sound]
'securedAmountOf_nonneg' depends on axioms: [propext, Classical.choice, Quot.sound]
'requiredAmountOf_nonneg' depends on axioms: [propext, Classical.choice, Quot.sound]
'base_eval' depends on axioms: [propext]
'aux_nonneg' depends on axioms: [propext, Classical.choice, Quot.sound]
'shortfall_zero_implies_projected_nonneg' depends on axioms: [propext, Classical.choice, Quot.sound]
'allowed_iff_gates' depends on axioms: [propext]
'blocked_iff_reason' depends on axioms: [propext]
'decisionState_blocked_not_pass_or_warn' depends on axioms: [propext]
'blocked_implies_reason_and_not_pass' depends on axioms: [propext]
'pass_implies_all_gates_pass' depends on axioms: [propext, Classical.choice, Quot.sound]
'overdueBlocked_implies_overdue_and_action' depends on axioms: [propext]
'secured_monotone_reduces_shortfall' depends on axioms: [propext, Classical.choice, Quot.sound]
'payment_preserves_allowed' depends on axioms: [propext, Classical.choice, Quot.sound]
'lineOpenAmount_nonneg' depends on axioms: [propext, Classical.choice, Quot.sound]
'lineOpenAmount_le_total' depends on axioms: [propext, Classical.choice, Quot.sound]
'lineOpenAmount_mono_delivered' depends on axioms: [propext, Classical.choice, Quot.sound]
'linesOpenAmount_nonneg' depends on axioms: [propext, Classical.choice, Quot.sound]
'linesOpenAmount_le_total' depends on axioms: [propext, Classical.choice, Quot.sound]
'openOrders_monotone_required' depends on axioms: [propext, Classical.choice, Quot.sound]
'resolvePolicy_exact_beats_fallback' depends on axioms: [propext]
'resolvePolicy_fallback_when_no_exact' depends on axioms: [propext]
'resolvePolicy_first_exact_wins' depends on axioms: [propext]
```

## Structured return

```json
{
  "skill": "lean-verification",
  "revision": "799b7ca1701266e7f7a30fb9b95e607be0d4d6d4",
  "status": "PARTIAL",
  "artifacts": ["artifacts/invariants-credit-control.yaml", "artifacts/lakefile.lean", "artifacts/lean-LEAN-CC-001.lean", "artifacts/lean-LEAN-CC-001.md"],
  "ids_created": ["LEAN-CC-001", "INV-CC-001", "INV-CC-002", "INV-CC-003", "INV-CC-004", "INV-CC-005", "INV-CC-006", "INV-CC-007", "EVID-LEAN-CC-001"],
  "checks": [
    {"id": "CHK-AXIOMS", "status": "PASS", "evidence": "25 #print axioms lines; no custom axioms, no sorry/admit/unsafe"},
    {"id": "CHK-MAPPING", "status": "PASS", "evidence": "all 7 approved INV-CC-* mapped to pure model theorems and Java evaluation core"},
    {"id": "CHK-BUILD", "status": "PASS", "evidence": "pinned Lean 4.37.1 / Lake 5.0.0-src+6be762c, exit 0"}
  ],
  "failures": [],
  "unverified": [
    "the theorems do not prove production Java code correct in full (conformance is by audit + BDD)",
    "currency conversion and BigDecimal rounding error bounds under the exact-cents model",
    "concurrent prepayment posting and policy uniqueness under database races",
    "liveness, concurrency interleavings and crash recovery (tlc unavailable)"
  ],
  "assurance_level": "A2-model-checked; formal definitions plus conformance audit and BDD, not a proof of the Java program",
  "next": ["implementation-conformance", "database-concurrency-verification", "tdd-property-testing"]
}
```
