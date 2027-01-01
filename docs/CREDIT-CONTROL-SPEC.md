# Credit Control Spec — Mandatory Prepayment and Ratio

**Status**: Implemented in `addons/credit_control`
**Scope**: A separate addon `credit_control` depending on `sale` (which already depends on `account`) provides credit-control policy, prepayment ratio evaluation, and an invoicing gate. It extends `sale.order` in place through the JDM `_inherit` mechanism without modifying `addons/sale`. Every model is a JDM `Record<T>` class compiled through `ModelClassCompiler`; all monetary arithmetic uses `DecimalMath` and `AccountModels.roundMoney`.
**Related documents**: `docs/ACCOUNT-ADDON.md` (§6 roles, §7 customer prepayments, §8 sale down payment invoices), `docs/ADDON-EXTENSION.md` (§7 `_inherit`), `docs/DEVELOPER-MODEL-API.md`, `docs/README.md`; `addons/credit_control/tests/features/credit_control.feature`, `addons/credit_control/tests/java/jodoo/addons/credit_control/CreditControlBddTest.java`.

## 1. Architecture and Stated Assumptions

Dependency graph: `base + web -> account -> sale -> credit_control`. `account` never depends on `sale` or `credit_control`; `sale` has no knowledge of credit control. `credit_control` publishes `CreditControlPolicy`, `CreditControlService`, and a `SaleOrderCreditControl` extension class declaring `_inherit = "sale.order"`, so the added fields and method layers are withdrawn automatically when the addon is uninstalled while `sale.order` records survive.

The following four decisions resolve the ambiguities in the request and are the contract of this spec. They are explicit assumptions, not yet confirmed by the user; changing any of them changes the formulas in §4.

1. **Ratio base**: the required prepayment is a percentage of the **sales order total** (`sum(quantity * price_unit)` over `sale.order.line`, rounded to currency precision), not a percentage of the amount exceeding the credit limit. This aligns with the existing `percent` parameter of `sale.order.action_create_down_payment_invoice`.
2. **Instrument**: either a posted **down payment invoice** (`account.move` with `is_down_payment = true`) or a posted **customer prepayment** (`account.payment` with `is_prepayment = true`) satisfies the requirement; both are counted toward the secured amount. No new payment instrument is introduced.
3. **Enforcement point**: `sale.order.action_create_invoice()` and `sale.order.action_post_invoice()` are overridden by the extension and fail closed when the required prepayment is not secured and policy enforcement is `block`. Invoicing is the earliest accounting consequence in jodoo, and both deposit instruments are already available on confirmed orders, so no change to `sale` itself is required.
4. **Scope**: policy is evaluated per `(company_id, partner_id)` with a company-wide fallback row (`partner_id = null`), using exact decimal amounts in company currency. Credit exposure is the sum of open AR residuals for the partner and company.

## 2. Problem and Goal

`addons/sale` already supports posting a down payment invoice by `amount` or `percent`, registering a customer prepayment, and reconciling both against customer invoices. It has no notion of customer creditworthiness: any confirmed order can be invoiced and posted regardless of existing open receivables or the customer's credit limit, and there is no rule that forces a deposit first.

Goal: let a company declare a credit limit and a mandatory prepayment percentage per customer, compute the exact deposit required for an order from posted accounting facts, and block customer invoicing until that deposit is secured. The accounting facts remain the single source of truth: `account.move`, `account.move.line`, and `account.payment` are read-only inputs to the evaluation; credit control never edits posted entries.

Non-goals: no delivery or stock module, no dunning/aging workflow, no automatic payment creation, no credit approval hierarchy, no cross-company credit pooling, no float accumulation, no changes to `account` or `sale` addon dependencies, no new HTTP routes.

## 3. Data Model

### 3.1 `CreditControlPolicy` — `credit.control.policy` (`_rec_name = "name"`)

Declared in `addons/credit_control/models/CreditControlPolicy.java` and registered through `CreditControlModels.modelClasses()`.

| Field | Type | Meaning |
| :--- | :--- | :--- |
| `name` | `Char`, required | Policy label |
| `company_id` | `Many2one("res.company")`, required | Company whose currency defines `credit_limit` |
| `partner_id` | `Many2one("res.partner")` | Customer; `null` marks the company-wide fallback policy |
| `credit_limit` | `Float`, required, default `0.0` | Maximum open AR in company currency; `0` means no credit granted |
| `prepayment_percent` | `Float`, required, default `0.0` | Percentage of order total required as prepayment, in `[0, 100]` |
| `prepayment_mode` | `Selection("down_payment_invoice", "customer_prepayment", "either")`, default `"either"` | Which instrument may satisfy the requirement |
| `enforcement` | `Selection("block", "warn")`, default `"block"` | Whether a shortfall blocks invoicing or only emits diagnostics |
| `active` | `Boolean`, default `true` | Policy enabled |

`@Constraint` `_check_policy`: `name` and `company_id` required; `credit_limit` finite and non-negative; `prepayment_percent` finite and in `[0, 100]`; valid `prepayment_mode` and `enforcement`. `@Constraint` `_check_unique_active`: at most one active policy per `(company_id, partner_id)` pair, with `partner_id = null` treated as its own key.

Policy resolution: exact `(company_id, partner_id)` policy first, then `(company_id, null)` fallback. When neither exists, credit control does not apply (`credit_state = "pass"`, required amount `0`).

### 3.2 Diagnostic fields on `sale.order`

Added by `SaleOrderCreditControl` (`_inherit = "sale.order"`) without changing existing `sale.order` state transitions:

| Field | Type | Meaning |
| :--- | :--- | :--- |
| `credit_policy_id` | `Integer` | Resolved policy id, or `null` |
| `credit_state` | `Selection("pass", "prepayment_required", "warn")`, default `"pass"` | Last evaluation result |
| `credit_required_amount` | `Float`, default `0.0` | Required prepayment in company currency |
| `credit_secured_amount` | `Float`, default `0.0` | Secured prepayment in company currency |
| `credit_shortfall` | `Float`, default `0.0` | `max(0, required - secured)` |

`credit_state = "prepayment_required"` indicates a blocking shortfall; `"warn"` indicates a shortfall under `enforcement = "warn"`. Diagnostics are written only after `allowed == true`; a failed `block` check throws before any `env.write`, so no diagnostic write or accounting change occurs.

## 4. Exact Evaluation Algorithm

`CreditControlService.evaluate(Env env, int orderId)` returns a `Map<String, Object>` containing `policy_id`, `order_total`, `company_currency_id`, `credit_limit`, `open_ar`, `available_credit`, `required_amount`, `secured_amount`, `shortfall`, `enforcement`, `state`, `allowed`. All amounts are company-currency values rounded with `AccountModels.roundMoney`; all additions and comparisons use `DecimalMath`.

1. **Order total**: `order_total = roundMoney(sum(quantity * price_unit))` over `sale.order.line` where `order_id = orderId`. This is the same base used by `action_create_down_payment_invoice` with `percent`.
2. **Currency conversion**: convert `order_total` (order `currency_id`) to company currency via `CurrencyService.convert(env, orderCurrency, companyCurrency, orderTotal, order.date, company, true)` when they differ. Customer prepayments and down payment invoices are likewise normalized to company currency before summation.
3. **Open AR**: sum `amount_residual` of posted `account.move` with `move_type = "out_invoice"`, `partner_id = order.partner_id`, `company_id = company`, `state = "posted"` (including `is_down_payment` invoices: they are real customer receivables until paid). Draft, cancelled, and `in_invoice` rows are excluded. `available_credit = max(0, credit_limit - open_ar)`.
4. **Trigger**: the policy applies unconditionally when `prepayment_percent > 0`. `credit_limit` bounds total exposure and is reported together with `open_ar` and `available_credit`; when `prepayment_percent = 0` the policy is credit-limit reporting only and does not require a deposit. Triggering only on credit excess (`open_ar + order_total > credit_limit`) is an explicit alternative recorded in §7.
5. **Required amount**: `required_amount = roundMoney(order_total * prepayment_percent / 100)` in company currency.
6. **Secured amount**: sum of
   - `account.move.amount_total` (converted to company currency) where `source_model = "sale.order"`, `source_id = orderId`, `move_type = "out_invoice"`, `is_down_payment = true`, `state = "posted"`;
   - `account.payment.amount` (converted to company currency) where `source_model = "sale.order"`, `source_id = orderId`, `payment_type = "inbound"`, `is_prepayment = true`, `state = "posted"`.
   Unrelated partner-level prepayments are not consumed silently; they must be linked to the order through `source_model` / `source_id`. Cancelled or draft payments and invoices contribute `0`. The raw total is reported without an artificial cap.
7. **Mode constraint**: when `prepayment_mode = "down_payment_invoice"`, only the first sum counts; when `"customer_prepayment"`, only the second; `"either"` counts both.
8. **Shortfall**: `shortfall = max(0, required_amount - secured_amount)`. `allowed = shortfall == 0 || enforcement == "warn"`. `state = shortfall == 0 ? "pass" : "warn" if enforcement == "warn" else "prepayment_required"`.

### 4.1 Gate wiring

`SaleOrderCreditControl` overrides `action_create_invoice()` and `action_post_invoice()`, calling `checkCredit(env, orderId)` before `invokeSuper()`:

- On `allowed == false`, it throws `IllegalArgumentException("credit control requires prepayment of <shortfall> before invoicing <order>")`. No invoice is created or posted, no diagnostic field is written, and no posted accounting record is modified.
- On `allowed == true`, it writes `credit_policy_id`, `credit_state`, `credit_required_amount`, `credit_secured_amount`, `credit_shortfall` and then delegates to `invokeSuper()`.
- `sale.order.action_confirm()`, `action_cancel()`, `action_create_down_payment_invoice()`, `action_register_prepayment()`, and `action_reconcile_payments()` remain untouched; on a company with no credit policy every existing `sale` behavior is unchanged.

## 5. Requirement Register

| ID | Requirement | Acceptance evidence |
| :--- | :--- | :--- |
| `CC-001` | Policy resolution prefers exact `(company, partner)` over `(company, null)` fallback; no policy means no credit control | `credit_control.feature` scenarios 1, 7 |
| `CC-002` | `prepayment_percent` is computed on the exact order total with `DecimalMath` rounding | scenario 2 |
| `CC-003` | A posted down payment invoice of `percent` satisfies the requirement and unblocks invoicing | scenario 2 |
| `CC-004` | A posted customer prepayment of the required amount satisfies the requirement | scenario 3 |
| `CC-005` | Down payment invoice and customer prepayment combine additively toward the required amount | scenario 4 |
| `CC-006` | Shortfall blocks invoicing and posting with no diagnostic write and a clear error message | scenario 5 |
| `CC-007` | `enforcement = "warn"` records diagnostics and permits invoicing | scenario 6 |
| `CC-008` | No changes to `sale`: order confirmation, draft restrictions and prepayment methods keep their original behavior | scenario 7 |
| `CC-009` | `prepayment_mode` restricts which instrument counts toward the secured amount | scenario 8 |
| `CC-010` | Open AR uses posted `out_invoice` residuals only; drafts and cancelled moves are excluded; `is_down_payment` invoices are included | scenario 9 |
| `CC-011` | Cross-currency amounts convert to company currency with `CurrencyService.convert` before comparison | scenario 10 |
| `CC-012` | `credit_limit` and `available_credit` are reported in the decision; positive `prepayment_percent` applies unconditionally | scenarios 1, 9 |
| `CC-013` | No posted `account.move` or `account.payment` is created or modified by credit evaluation | scenario 5 and all scenarios |

Gherkin scenarios correspond 1:1 to `@Test` methods in `CreditControlBddTest`; installing `credit_control` automatically pulls in `sale` and `account`.

## 6. Security, Roles and UI Boundary

- `credit_control` declares three `res.groups.privilege` rows and three `res.groups` rows in `security/credit_control_groups.xml` (`group_credit_control_readonly` ⊂ `group_credit_control_user` ⊂ `group_credit_control_manager`), reusing the `Sales` category created by the `sale` manifest. `security/ir.model.access.csv` grants `credit.control.policy` access with the global (empty `group_id`) row pattern used by other addons.
- `views/credit_control_views.xml` declares policy list/form views, a `Credit Control Policies` action and a `Credit Control` menu under `sale.menu_sale`, plus a `mode = "extension"` view on `sale.view_sale_order_form` that inserts `credit_state`, `credit_required_amount`, `credit_secured_amount` and `credit_shortfall` after `amount_total`. The `Create Down Payment` and `Register Prepayment` buttons remain unchanged.
- No new HTTP route is added: `/sale/order/<int:id>/create_down_payment` and `/sale/order/<int:id>/register_prepayment` already exist, and invoicing uses the existing `/sale/order/<int:id>/create_invoice` and `/sale/order/<int:id>/post_invoice` routes.

## 7. Boundaries and Open Decisions

- Credit evaluation reads posted accounting records only; it never performs reconciliation, posts entries, or mutates `account.move` / `account.payment`.
- Existing `sale` and `account` BDD expectations remain valid: installing `credit_control` without any policy leaves all prior workflows unchanged; uninstalling `credit_control` withdraws its extension fields, method layers, policy model, views and groups while `sale.order` records survive.
- Open decisions to confirm before changing behavior:
  1. Deposit base: order total (this spec) vs. amount exceeding `available_credit`.
  2. Trigger: unconditional positive `prepayment_percent` (this spec) vs. only when `open_ar + order_total > credit_limit`.
  3. Credit limit enforcement: advisory only (this spec) vs. a separate hard block when `open_ar + order_total > credit_limit` even with a 100% deposit.
  4. Partner-level prepayments: strict order-source linking (this spec) vs. consuming any unreconciled customer prepayment.
  5. Enforcement point: invoicing (this spec) vs. order confirmation, if a future `sale` change permits draft deposits.
