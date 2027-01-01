# Credit Control Spec — Prepayment, Credit Balance and Overdue Control

**Status**: Implemented in `addons/credit_control`
**Scope**: A separate addon `credit_control` depending on `sale` (which already depends on `account`) provides credit-control policy and three control points — mandatory prepayment ratio, credit balance, and overdue behavior — evaluated before delivery and before invoicing. It extends `sale.order` and `sale.order.line` in place through the JDM `_inherit` mechanism; the credit-free delivery primitive `sale.order.action_deliver` lives in `addons/sale`. Every model is a JDM `Record<T>` class compiled through `ModelClassCompiler`; all monetary arithmetic uses `DecimalMath` and `AccountModels.roundMoney`.
**Related documents**: `docs/ACCOUNT-ADDON.md` (§6 roles, §7 customer prepayments, §8 sale down payment invoices), `docs/ADDON-EXTENSION.md` (§7 `_inherit`), `docs/DEVELOPER-MODEL-API.md`, `docs/README.md`; `addons/credit_control/tests/features/credit_control.feature`, `addons/credit_control/tests/java/jodoo/addons/credit_control/CreditControlBddTest.java`.

## 1. Architecture and Confirmed Decisions

Dependency graph: `base + web -> account -> sale -> credit_control`. `account` never depends on `sale` or `credit_control`; `sale` has no knowledge of credit control. `credit_control` publishes `CreditControlPolicy`, `CreditControlService`, and two extension classes declaring `_inherit = "sale.order"` and `_inherit = "sale.order.line"`, so added fields and method layers are withdrawn automatically when the addon is uninstalled while `sale.order` and `sale.order.line` records survive.

Confirmed decisions governing the contract:

1. **Ratio base**: the required prepayment percentage applies to the **sales order total** (`sum(quantity * price_unit)` over `sale.order.line`, rounded to currency precision).
2. **Instrument**: either a posted **down payment invoice** (`account.move` with `is_down_payment = true`) or a posted **customer prepayment** (`account.payment` with `is_prepayment = true`) satisfies the requirement; both are counted toward the secured amount.
3. **Three control points**: delivery and invoicing evaluate the same three gates — (1) prepayment before delivery, (2) credit balance, (3) overdue behavior.
4. **Delivery carrier**: `sale.order.action_deliver` is the credit-free delivery primitive in `addons/sale`; `SaleOrderCreditControl` overrides it through `_inherit` and checks credit before `invokeSuper()`. It supports full delivery or explicit per-line `qty_delivered` / `will_fulfill` updates.
5. **Double gate**: the identical `checkCredit(env, orderId, context)` runs before `action_deliver()`, before `action_create_invoice()`, and before `action_post_invoice()`. An overdue invoice arising between delivery and invoicing therefore still blocks invoicing.
6. **Scope**: policy is evaluated per `(company_id, partner_id)` with a company-wide fallback row (`partner_id = null`), using exact decimal amounts in company currency.
7. **Credit balance**: `credit_balance = credit_limit - open_ar - open_orders`, where `open_orders` includes the current order's remaining unfulfilled amount, so the balance is the **projected balance after full fulfillment** (预期情况). The expected balance net of the current order's collected prepayments is `projected_balance = credit_balance + secured_amount`.
8. **Partial fulfillment**: `sale.order.line` carries `qty_delivered` (delivered quantity) and `will_fulfill` (whether the line will continue fulfillment). Open amount of a line is `max(0, quantity - qty_delivered) * price_unit`; lines with `will_fulfill = false` are excluded from open orders.
9. **Required amount**: `required_amount = max(order_total * prepayment_percent / 100, balance_gap)`, where `balance_gap = max(0, -credit_balance)`. A prepayment covering the gap brings `projected_balance >= 0` and unblocks both delivery and invoicing.
10. **Overdue behavior**: a policy chooses `overdue_action = allow | warn | block` and `overdue_grace_days >= 0`. Overdue trade receivables are posted `out_invoice` residuals with `invoice_date_due < today - overdue_grace_days`, excluding `is_down_payment = true`. `block` blocks delivery and invoicing, `warn` emits diagnostics only, `allow` has no effect.

## 2. Problem and Goal

`addons/sale` already supports confirming orders, delivering lines, posting a down payment invoice by `amount` or `percent`, registering a customer prepayment, and reconciling both against customer invoices. It has no notion of customer creditworthiness: any confirmed order can be delivered and invoiced regardless of missing deposits, existing receivables, other open orders, partially delivered quantities, or overdue invoices.

Goal: let a company declare a credit limit, a mandatory prepayment percentage, and an overdue policy per customer; compute the exact deposit required from posted accounting facts and remaining fulfillment obligations; and block delivery and invoicing until the deposit is secured, the projected balance is non-negative, and overdue policy permits the operation. `account.move`, `account.move.line`, and `account.payment` remain the single source of truth for accounting facts and are read-only inputs; credit control never edits posted entries.

Non-goals: no delivery or stock module (fulfillment quantities are recorded on order lines), no dunning/aging workflow, no automatic payment creation, no credit approval hierarchy, no cross-company credit pooling, no float accumulation, no changes to `account` addon dependencies, no credit logic inside `addons/sale`.

## 3. Data Model

### 3.1 `CreditControlPolicy` — `credit.control.policy` (`_rec_name = "name"`)

Declared in `addons/credit_control/models/CreditControlPolicy.java` and registered through `CreditControlModels.modelClasses()`.

| Field | Type | Meaning |
| :--- | :--- | :--- |
| `name` | `Char`, required | Policy label |
| `company_id` | `Many2one("res.company")`, required | Company whose currency defines `credit_limit` |
| `partner_id` | `Many2one("res.partner")` | Customer; `null` marks the company-wide fallback policy |
| `credit_limit` | `Float`, required, default `0.0` | Maximum credit extended in company currency |
| `prepayment_percent` | `Float`, required, default `0.0` | Percentage of order total required as prepayment, in `[0, 100]` |
| `prepayment_mode` | `Selection("down_payment_invoice", "customer_prepayment", "either")`, default `"either"` | Which instrument may satisfy the requirement |
| `enforcement` | `Selection("block", "warn")`, default `"block"` | Whether a prepayment or balance shortfall blocks or only emits diagnostics |
| `overdue_action` | `Selection("allow", "warn", "block")`, default `"block"` | Action when overdue trade receivables exist |
| `overdue_grace_days` | `Integer`, default `0` | Days of grace before an unpaid due invoice counts as overdue |
| `active` | `Boolean`, default `true` | Policy enabled |

`@Constraint` `_check_policy`: `name` and `company_id` required; `credit_limit` finite and non-negative; `prepayment_percent` finite and in `[0, 100]`; valid `prepayment_mode`, `enforcement`, `overdue_action`; `overdue_grace_days` non-negative. `@Constraint` `_check_unique_active`: at most one active policy per `(company_id, partner_id)` pair, with `partner_id = null` treated as its own key.

Policy resolution: exact `(company_id, partner_id)` policy first, then `(company_id, null)` fallback. When neither exists, credit control does not apply (`credit_state = "pass"`, required amount `0`, overdue amount `0`).

### 3.2 Fulfillment fields on `sale.order.line`

Added by `SaleOrderLineCreditControl` (`_inherit = "sale.order.line"`):

| Field | Type | Meaning |
| :--- | :--- | :--- |
| `qty_delivered` | `Float`, default `0.0` | Quantity already fulfilled; finite and `<= quantity` |
| `will_fulfill` | `Boolean`, default `true` | Whether the line will continue fulfillment; `false` excludes the line from open orders |

`@Constraint` `_check_fulfillment` rejects negative, non-finite, or over-ordered `qty_delivered`. A partially fulfilled line that will not continue (`will_fulfill = false`) keeps its `qty_delivered` for audit but contributes `0` to open orders.

### 3.3 Diagnostic fields on `sale.order`

Added by `SaleOrderCreditControl` (`_inherit = "sale.order"`) without changing existing state transitions:

| Field | Type | Meaning |
| :--- | :--- | :--- |
| `credit_policy_id` | `Integer` | Resolved policy id, or `null` |
| `credit_state` | `Selection("pass", "prepayment_required", "balance_exceeded", "overdue_blocked", "warn")`, default `"pass"` | Last evaluation result |
| `credit_required_amount` | `Float`, default `0.0` | `max(percent amount, balance gap)` in company currency |
| `credit_secured_amount` | `Float`, default `0.0` | Secured prepayment in company currency |
| `credit_open_orders` | `Float`, default `0.0` | Remaining unfulfilled amount of confirmed/done orders |
| `credit_balance` | `Float`, default `0.0` | `credit_limit - open_ar - open_orders` |
| `credit_projected_balance` | `Float`, default `0.0` | `credit_balance + secured_amount` |
| `credit_shortfall` | `Float`, default `0.0` | `max(0, required - secured)` |
| `credit_overdue_amount` | `Float`, default `0.0` | Overdue trade receivable residual in company currency |
| `credit_overdue_state` | `Selection("none", "allow", "warn", "block")`, default `"none"` | Overdue gate result |

Diagnostics are written only after `allowed == true`; a failed `block` check throws before any `env.write`, so no diagnostic write, delivery quantity update, or accounting change occurs.

## 4. Exact Evaluation Algorithm

`CreditControlService.evaluate(Env env, int orderId)` returns a `Map<String, Object>` containing `policy_id`, `order_total`, `company_currency_id`, `credit_limit`, `open_ar`, `open_orders`, `credit_balance`, `projected_balance`, `balance_gap`, `available_credit`, `required_amount`, `secured_amount`, `shortfall`, `enforcement`, `overdue_amount`, `overdue_action`, `overdue_grace_days`, `overdue_state`, `prepayment_state`, `balance_state`, `reason`, `state`, `allowed`. All amounts are company-currency values rounded with `AccountModels.roundMoney`; all additions and comparisons use `DecimalMath`.

1. **Order total**: `order_total = roundMoney(sum(quantity * price_unit))` over `sale.order.line` where `order_id = orderId`. This is the base for `prepayment_percent`; lines with `will_fulfill = false` still belong to the order total for the ratio, while open-order exposure uses only continuing lines.
2. **Currency conversion**: convert `order_total` (order `currency_id`) to company currency via `CurrencyService.convert(env, orderCurrency, companyCurrency, orderTotal, order.date, company, true)` when they differ. Open orders, customer prepayments, down payment invoices, and overdue receivables are likewise normalized to company currency before summation.
3. **Open AR (`open_ar`)**: sum `amount_residual` of posted `account.move` with `move_type = "out_invoice"`, `partner_id = order.partner_id`, `company_id = company`, `state = "posted"` (including `is_down_payment` invoices: they are real customer receivables until paid). Draft, cancelled, and `in_invoice` rows are excluded. `available_credit = max(0, credit_limit - open_ar)`.
4. **Open orders (`open_orders`)**: over all `sale.order` with `partner_id`, `company_id`, `state in ("confirmed", "done")`, sum line amounts `max(0, quantity - qty_delivered) * price_unit` for `will_fulfill = true` lines, converted to company currency. Draft and cancelled orders, lines with `will_fulfill = false`, and fully delivered lines contribute `0`. The evaluation order itself is included, which is what makes the balance a projected (预期) balance.
5. **Credit balance**: `credit_balance = credit_limit - open_ar - open_orders`; `balance_gap = max(0, -credit_balance)`.
6. **Percent amount**: `percent_amount = roundMoney(order_total * prepayment_percent / 100)`. A positive `prepayment_percent` applies unconditionally; `credit_limit` additionally caps exposure through `balance_gap`.
7. **Secured amount**: sum of
   - `account.move.amount_total` (converted to company currency) where `source_model = "sale.order"`, `source_id = orderId`, `move_type = "out_invoice"`, `is_down_payment = true`, `state = "posted"`;
   - `account.payment.amount` (converted to company currency) where `source_model = "sale.order"`, `source_id = orderId`, `payment_type = "inbound"`, `is_prepayment = true`, `state = "posted"`.
   Unrelated partner-level prepayments are not consumed silently. Cancelled or draft payments and invoices contribute `0`. The raw total is reported without an artificial cap.
8. **Mode constraint**: `prepayment_mode = "down_payment_invoice"` counts only the first sum; `"customer_prepayment"` only the second; `"either"` counts both.
9. **Prepayment and balance gates**: `required_amount = max(percent_amount, balance_gap)`; `projected_balance = credit_balance + secured_amount`; `shortfall = max(0, required_amount - secured_amount)`. `prepayment_state` is `pass` / `warn` / `prepayment_required` according to `shortfall` and `enforcement`; `balance_state` is `pass` / `warn` / `balance_exceeded` according to `projected_balance` and `enforcement`. When `shortfall == 0` and `enforcement = "block"`, `secured_amount >= balance_gap` guarantees `projected_balance >= 0`.
10. **Overdue gate**: `overdue_amount` sums `amount_residual` of posted `out_invoice` moves for the partner and company with `is_down_payment = false` and `invoice_date_due < LocalDate.now() - overdue_grace_days`, converted to company currency. Down payment invoices are excluded because they are the deposit instrument itself; their unpaid residual already affects `open_ar`, `credit_balance`, and `balance_gap`. `overdue_state` is `"none"` when `overdue_amount == 0`, otherwise the configured `overdue_action` (`allow`, `warn`, or `block`).
11. **Combined decision**: `allowed = !(prepayment blocking) && !(balance blocking) && !(overdue blocking)`. `state` is `prepayment_required` (prepayment blocked), `balance_exceeded` (balance blocked), `overdue_blocked` (overdue blocked), `warn` (any warning), or `pass`. `reason` carries the blocking message: required prepayment shortfall, balance excess, or overdue receivables total. Precedence is prepayment, then balance, then overdue.

### 4.1 Gate wiring

`SaleOrderCreditControl` overrides `action_deliver(Object... args)`, `action_create_invoice()`, and `action_post_invoice()`, calling `checkCredit(env, orderId, context)` before `invokeSuper()`:

- On `allowed == false`, it throws `IllegalArgumentException("<reason> before <delivery|invoicing> <order>")`. No delivery quantity is written, no invoice is created or posted, no diagnostic field is updated, and no posted accounting record is modified.
- On `allowed == true`, it writes all diagnostic fields from §3.3 and delegates to `invokeSuper()`.
- `sale.order.action_confirm()`, `action_cancel()`, `action_create_down_payment_invoice()`, `action_register_prepayment()`, and `action_reconcile_payments()` remain untouched; on a company with no credit policy every existing `sale` behavior is unchanged.

### 4.2 Delivery primitive in `sale`

`sale.order.action_deliver(Object... args)` requires state `confirmed` or `done`. With no arguments (or an options map without `lines`), every `will_fulfill = true` line is marked fully delivered (`qty_delivered = quantity`). With `lines = [{line_id, qty_delivered?, will_fulfill?}]`, each line must belong to the order, `qty_delivered` must be finite, not below the current delivered quantity, and not above `quantity`. Invalid delivery attempts fail closed before any write. Credit logic is absent from `sale`; the credit gate is contributed solely by `credit_control`.

## 5. Requirement Register

| ID | Requirement | Acceptance evidence |
| :--- | :--- | :--- |
| `CC-001` | Policy resolution prefers exact `(company, partner)` over `(company, null)` fallback; no policy means no credit control | `credit_control.feature` scenarios 1, 7 |
| `CC-002` | `prepayment_percent` is computed on the exact order total with `DecimalMath` rounding | scenario 2 |
| `CC-003` | A posted down payment invoice of `percent` satisfies the requirement and unblocks invoicing | scenario 2 |
| `CC-004` | A posted customer prepayment of the required amount satisfies the requirement | scenario 3 |
| `CC-005` | Down payment invoice and customer prepayment combine additively toward the required amount | scenario 4 |
| `CC-006` | Shortfall blocks invoicing and posting without creating an invoice or diagnostic write | scenario 5 |
| `CC-007` | `enforcement = "warn"` records diagnostics and permits invoicing | scenario 6 |
| `CC-008` | No changes to credit behavior on `sale`: order confirmation, draft restrictions and prepayment methods keep their original behavior | scenario 7 |
| `CC-009` | `prepayment_mode` restricts which instrument counts toward the secured amount | scenario 8 |
| `CC-010` | Open AR uses posted `out_invoice` residuals only; drafts and cancelled moves are excluded; `is_down_payment` invoices are included | scenario 9 |
| `CC-011` | Cross-currency amounts convert to company currency with `CurrencyService.convert` before comparison | scenario 10 |
| `CC-012` | `credit_limit` and `available_credit` are reported in the decision; positive `prepayment_percent` applies unconditionally | scenarios 1, 9 |
| `CC-013` | No posted `account.move` or `account.payment` is created or modified by credit evaluation | scenario 5 and all scenarios |
| `CC-014` | `credit_balance = credit_limit - open_ar - open_orders`; `balance_gap` raises the required prepayment above the ratio when the balance is negative | scenario 11 |
| `CC-015` | `qty_delivered` reduces open order amount; `qty_delivered > quantity` fails closed | scenario 12 |
| `CC-016` | `will_fulfill = false` lines are excluded from open orders | scenario 13 |
| `CC-017` | `credit_open_orders`, `credit_balance` and `credit_projected_balance` diagnostics report the expected balance after prepayment | scenario 14 |
| `CC-018` | Delivery before prepayment is blocked; paying the remaining deposit unblocks delivery and invoicing | scenario 15 |
| `CC-019` | Delivery requires the credit balance gap to be covered; projected balance reaches zero | scenario 16 |
| `CC-020` | `overdue_action = "block"` on past-due trade receivables blocks delivery and invoicing with `overdue_blocked` state and no diagnostic write | scenario 17 |
| `CC-021` | `overdue_action = "allow"` permits delivery and invoicing while recording `overdue_amount` and `overdue_state` | scenario 18 |
| `CC-022` | `overdue_action = "warn"` permits delivery and invoicing with `warn` state and overdue diagnostics | scenario 19 |
| `CC-023` | `overdue_grace_days` excludes invoices due within the grace window; extending the grace unblocks delivery | scenario 20 |
| `CC-024` | Double gate: an overdue invoice arising after delivery still blocks final invoice creation | scenario 21 |

Gherkin scenarios correspond 1:1 to `@Test` methods in `CreditControlBddTest`; installing `credit_control` automatically pulls in `sale` and `account`.

## 6. Security, Roles and UI Boundary

- `credit_control` declares three `res.groups.privilege` rows and three `res.groups` rows in `security/credit_control_groups.xml` (`group_credit_control_readonly` ⊂ `group_credit_control_user` ⊂ `group_credit_control_manager`), reusing the `Sales` category created by the `sale` manifest. `security/ir.model.access.csv` grants `credit.control.policy` access with the global (empty `group_id`) row pattern used by other addons.
- `views/credit_control_views.xml` declares policy list/form views (including `overdue_action` and `overdue_grace_days`), a `Credit Control Policies` action and a `Credit Control` menu under `sale.menu_sale`, plus two `mode = "extension"` views: `sale.view_sale_order_form` gains `credit_state`, `credit_required_amount`, `credit_secured_amount`, `credit_open_orders`, `credit_balance`, `credit_projected_balance`, `credit_shortfall`, `credit_overdue_amount`, `credit_overdue_state` after `amount_total`; `sale.view_sale_order_line_list` gains `qty_delivered` and `will_fulfill` after `price_unit`. `sale.view_sale_order_form` adds the credit-free `Deliver` button.
- HTTP routes: `/sale/order/<int:id>/deliver` (POST, `user`) invokes `action_deliver`; `/sale/order/<int:id>/create_invoice`, `/post_invoice`, `/create_down_payment`, `/register_prepayment`, `/reconcile_payments` are unchanged. The credit gate is inherited by the delivery and invoicing routes automatically.

## 7. Boundaries and Open Decisions

- Credit evaluation reads posted accounting records and order-line fulfillment facts only; it never performs reconciliation, posts entries, or mutates `account.move` / `account.payment`.
- Prepayments secured on other orders are not deducted from `open_orders`; only the current order's `secured_amount` offsets `credit_balance` when computing `projected_balance`.
- Down payment invoices are excluded from `overdue_amount` to avoid blocking delivery on the deposit instrument itself, while remaining in `open_ar` and `credit_balance`.
- Existing `sale` and `account` BDD expectations remain valid: installing `credit_control` without any policy leaves all prior workflows unchanged; uninstalling `credit_control` withdraws its extension fields, method layers, policy model, views and groups while `sale.order` and `sale.order.line` records survive.
- Remaining open decision: partner-level prepayments — strict order-source linking (this spec) vs. consuming any unreconciled customer prepayment.

## 8. Formal verification boundary

`LEAN-CC-001` (`artifacts/lean-LEAN-CC-001.lean`, report `artifacts/lean-LEAN-CC-001.md`, invariant registry `artifacts/invariants-credit-control.yaml`) proves `INV-CC-001..007` over a pure exact-cents model of §4 (`Policy`, `Facts`, `OrderLine`, `resolvePolicy`, `baseDecision`, `decisionState`, `evaluate`). Lean 4.37.1 / Lake 5.0.0-src+6be762c, Std/Init only, exit 0, no `sorry`/`admit`/`unsafe`/custom axioms, `#print axioms` standard-only. The proof covers prepayment sufficiency, gate/no-silent-pass consistency, state precedence, payment monotonicity, bounded line exposure, open-order monotonicity, and exact-over-fallback policy resolution.

Conformance with the Java path is an audit plus BDD evidence, not a proof that the Java program is correct: currency conversion and rounding error bounds, concurrent posting/policy races, `LocalDate.now()` clock behavior, liveness, and crash recovery remain unverified. The formal preconditions `ASSUME-CC-LINE-VALID` / `ValidLine` / `ValidFacts` are enforced by finite and range checks in `SaleOrderLine._check_line` and `SaleOrderLineCreditControl._check_fulfillment`, with hostile-input regressions in `SaleAccountingBddTest` and `CreditControlBddTest`.
