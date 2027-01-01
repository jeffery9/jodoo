# Account MVP Addon (jodoo Java/JDM Implementation)

**Architecture source:** `ACC-SPEC-001` (Account MVP Product & Architecture Specification)  
**Implementation platform:** jodoo pure-JDK Java + JDM `Record<T>` model classes  
**Scope:** Phases 1–5 of ACC-SPEC-001 plus minimal `sale` / `purchase` source-document addons  
**Code language:** English only, per repository rules

## 1. Platform Mapping

ACC-SPEC-001 targets Odoo 19 EE / Odoo 20 Python source. This repository is jodoo, a pure
Java 17 / JDM Active Record runtime with no Python/Odoo source tree. The implementation preserves
Odoo-native accounting semantics and model names while using jodoo's compiler, ORM and services:

| ACC-SPEC-001 concept | jodoo implementation |
| :--- | :--- |
| Odoo ORM models | JDM `Record<T>` classes compiled by `ModelClassCompiler` via `AddonCode.modelClasses()` |
| Model inheritance / mixins | Static `_inherit` / `_inherits` where needed; JDM `@Constraint` for invariants |
| Exact decimal arithmetic | `jodoo.core.expr.DecimalMath` (`BigDecimal`, `HALF_UP`) |
| Multi-currency conversion | `jodoo.core.res.CurrencyService` over `res.currency` / `res.currency.rate` |
| Company boundary | `jodoo.core.res.CompanyService` + `company_id` on every accounting record |
| Partner /.users / ACL | `res.partner`, `res.users`, `ir.model.access.csv`, `AclService` |
| Journal entry as source of truth | `account.move` + `account.move.line`, single unified entry model |
| Reconciliation relationship | `account.partial.reconcile` and `account.full.reconcile` over move lines |
| Analytic distribution | `analytic_distribution` JSON text per `account.move.line` + `account.analytic.line` |
| Views / actions / menus / reports | QWeb templates, `ir.ui.view`, `ir.actions.act_window`, `ir.ui.menu`, `ir.actions.report` |

No Gherkin scenario is satisfied by hiding a menu or view; every P0 scenario is backed by
accounting fact rows (`account.move.line`), reconciliation links or analytic lines.

## 2. Addon Dependency Direction

```text
base + web -> account -> sale, purchase
```

`account`, `sale` and `purchase` are opt-in (`auto_install = false`) so existing
addon test runtimes are unaffected. `sale` and `purchase` depend directly on
`account`: `sale.order` declares `action_create_invoice` / `action_post_invoice`,
and `purchase.order` declares `action_create_bill` / `action_post_bill`, both
calling `AccountInvoiceService.createFromOrder` and `AccountPostingService.post`
plus HTTP routes under `/sale/` and `/purchase/`. Integration always flows from
the business document into `account.move`; `account` never reads `sale.order` or
`purchase.order` models (ACC-SPEC-001 §13.1).

## 3. Model Inventory

### `account` addon (`addons/account/models/`)

| Model | Responsibility | Spec IDs |
| :--- | :--- | :--- |
| `account.group` | Account code-prefix grouping | AC-002 |
| `account.account` | Chart of accounts, account type, reconcile flag, company | AC-001..003 |
| `account.journal` | Sale/Purchase/Bank/Cash/General journals, numbering | AC-004, AC-005 |
| `account.tax` | Percentage/fixed tax, tax-use, tax account mapping | AC-012 |
| `account.fiscal.position` / `.tax` | Partner/country tax mapping | AC-013 |
| `account.payment.term` / `.line` | Due dates and installment percentages | INV-002, PAY-002 |
| `account.lock.date` | Tax / accounting lock dates | AC-009 |
| `account.move` | Journal entry, invoice, vendor bill, credit note, payment entry | AC-006..009, INV-001..004, PAY-003 |
| `account.move.line` | Debit/credit lines, currency amounts, tax, analytic distribution | AC-007, AC-010..012, ANA-003..005 |
| `account.payment.method` | Payment method catalog | PAY-001 |
| `account.payment` | Customer payment, vendor payment, internal transfer | PAY-001..008 |
| `account.bank.statement` / `.line` | Statements, imported lines, duplicate detection | BANK-001..007 |
| `account.partial.reconcile` | Partial line-to-line reconciliation + exchange difference | REC-001, REC-002, REC-005 |
| `account.full.reconcile` | Completed reconciliation set | REC-003, REC-006 |
| `account.analytic.plan` | Cost Center, Profit Center plans | ANA-001 |
| `account.analytic.account` | Analytic accounts per plan | ANA-002 |
| `account.audit.log` | Append-only posting, reversal and reconciliation audit trail | §12.3 |

### `sale` / `purchase` addons

`sale` (`depends = ["account"]`) provides `sale.order` / `sale.order.line` and
`purchase` (`depends = ["account"]`) provides `purchase.order` /
`purchase.order.line` with partner, currency, lines (description, account,
quantity, unit price, tax, analytic distribution) and
`action_confirm` / `action_done` / `action_cancel`. Their invoicing methods
create draft customer invoices or vendor bills in `account.move`, post them
through the accounting engine, and write back `invoice_id` / `invoice_state`.
`sale.order` also registers customer prepayments (`inbound`, `is_prepayment = true`)
and `purchase.order` registers supplier payments or prepayments (`outbound`,
`is_prepayment` optional); both expose `action_reconcile_payments` to settle open
payments against their posted invoices or bills. Traceability uses
`source_model` / `source_id` on `account.move`, `account.move.line` and
`account.payment`.

## 4. Accounting Invariants

1. **Balance:** every posted `account.move` has `sum(debit) == sum(credit)` in company currency
   and balanced `amount_currency` groups per currency (P-01, AC-007).
2. **Immutability:** a posted move cannot be edited or unlinked; corrections use a reversing move
   (`action_reverse`) or credit note (AC-008).
3. **Lock dates:** posting, editing, reconciling or reversing dated on/before an active lock date
   is rejected for non-superusers (AC-009).
4. **Reconciliation as line relation:** `account.partial.reconcile` links one debit line and one
   credit line on a reconcile-enabled account; invoice/payment state is derived from matched
   amounts, never from a standalone boolean (P-04, REC-001).
5. **Company boundary:** every accounting record and analytic distribution must belong to the
   same company as its move (§12.5, ANA-004).
6. **Analytic consistency:** per plan, distribution percentages sum to exactly 100 and are split
   into `account.analytic.line` rows in `DecimalMath` (ANA-003..005).
7. **Fail-closed posting:** validation and posting run in one transaction; any error leaves no
   partial move lines (§12.1).

## 5. Implementation Phases and Verification

| Phase | Deliverable | Gate |
| :--- | :--- | :--- |
| 1 | Accounting core models, posting engine, lock dates, tax & currency | Gherkin Phase 1 scenarios green |
| 2 | Invoice, payment, minimal `sale` and `purchase`, O2C/P2P | T-001, T-002, T-003, T-006, T-007, T-008, T-011, T-012 green |
| 3 | Bank statements, duplicate detection, partial/full reconciliation, write-off, exchange difference, reversal, matching | T-004, T-005, T-009, T-010, T-013 green |
| 4 | Analytic plans/accounts, distribution validation and propagation | T-014, T-015 green |
| 5 | GL, trial balance, balance sheet, P&L, aged AR/AP, analytic reports, UI | T-016..T-020 green, full Java/JS suite green, browser screenshots |

Feature files:
`addons/account/tests/features/account_mvp.feature`,
`addons/sale/tests/features/sale_accounting.feature`,
`addons/purchase/tests/features/purchase_accounting.feature`.

BDD Java suites:
`addons/account/tests/java/jodoo/addons/account/AccountMvpBddTest.java`,
`addons/account/tests/java/jodoo/addons/account/AccountRolesBddTest.java`,
`addons/sale/tests/java/jodoo/addons/sale/SaleAccountingBddTest.java`,
`addons/purchase/tests/java/jodoo/addons/purchase/PurchaseAccountingBddTest.java`.

## 6. User Roles and Groups

Each addon declares three `res.groups.privilege` entries and three `res.groups` entries
in `security/<addon>_groups.xml` (Odoo 19 privilege binding via `privilege_id` and
`sequence`; no `category_id` on `res.groups`). The `ir.module.category` rows
(Accounting / Sales / Purchase) come from the addon manifests.

| Addon | Group (`xmlid`) | Implies |
| :--- | :--- | :--- |
| `account` | `account.group_account_readonly` — Financial Read-only | — |
| `account` | `account.group_account_user` — Accountant | `group_account_readonly` |
| `account` | `account.group_account_manager` — Accounting Manager | `group_account_user` |
| `sale` | `sale.group_sale_readonly` — Sales Read-only | — |
| `sale` | `sale.group_sale_user` — Salesperson | `group_sale_readonly` |
| `sale` | `sale.group_sale_manager` — Sales Manager | `group_sale_user` |
| `purchase` | `purchase.group_purchase_readonly` — Purchase Read-only | — |
| `purchase` | `purchase.group_purchase_user` — Purchaser | `group_purchase_readonly` |
| `purchase` | `purchase.group_purchase_manager` — Purchase Manager | `group_purchase_user` |

```text
manager -> user -> readonly      (within each addon, via implied_ids)
sale / purchase groups  -/->     account groups   (no automatic implication)
account manager         -/->     sale / purchase groups
```

Role boundaries:

- **Financial Read-only**: read chart of accounts, journals, taxes, entries, payments,
  bank statements, analytic data and financial reports; no posting or reconciliation.
- **Accountant**: draft/post/cancel/reverse moves, register payments, import bank
  statements and reconcile or write off lines. Lock dates and posted-move immutability
  are enforced for every non-superuser regardless of group membership.
- **Accounting Manager**: configure accounts, journals, taxes, fiscal positions,
  payment terms, analytic plans and lock dates; implies Accountant.
- **Salesperson / Purchaser**: create, confirm and complete orders, create draft
  customer invoices or vendor bills, and register customer prepayments or supplier
  payments; posting accounting entries is an accounting duty and requires
  `account.group_account_user`.
- **Sales / Purchase Manager**: full order management; implies the corresponding user
  group. Cross-module roles are composed explicitly on the user to preserve separation
  of duties between ordering and posting.

`res.groups.implied_ids` provides transitive `all_implied_ids`, user `all_group_ids`
and `session_info.groups` publication through `GroupService`. Current
`security/ir.model.access.csv` files still carry global (empty `group_id`) rows, so
model-level ACL enforcement can later bind those rows to these groups without
renaming any group or xmlid.

Feature file: `addons/account/tests/features/account_roles.feature`.

## 7. Customer Prepayments and Supplier Payments

Both order addons register posted `account.payment` rows on the company's bank journal
and link them back through `source_model` / `source_id`:

| Order method | Order state | `payment_type` | `is_prepayment` | Destination account |
| :--- | :--- | :--- | :--- | :--- |
| `sale.order.action_register_prepayment` | confirmed / done | `inbound` | `true` | `Customer Prepayments` (`liability_current`) |
| `purchase.order.action_register_payment` | confirmed / done | `outbound` | `false` by default | `Accounts Payable` (`liability_payable`) |
| `purchase.order.action_register_payment` with `is_prepayment = true` | confirmed / done | `outbound` | `true` | `Vendor Prepayments` (`asset_current`) |

`action_reconcile_payments` settles all open payments sourced from the order against
all posted invoices or bills sourced from the same order, creating
`account.partial.reconcile` links and updating `account.payment.residual` from the
payment's destination line. HTTP routes:
`/sale/order/<id>/register_prepayment`, `/sale/order/<id>/reconcile_payments`,
`/purchase/order/<id>/register_payment`, `/purchase/order/<id>/reconcile_payments`.

## 8. Sale Down Payment Invoices

A sale down payment is a **posted customer invoice** (`account.move` with
`move_type = out_invoice` and `is_down_payment = true`), distinct from a customer
prepayment (`account.payment`, §7). Both mechanisms coexist on the same sales order:

| Mechanism | Record | Account effect | Settlement |
| :--- | :--- | :--- | :--- |
| Customer prepayment | `account.payment`, `inbound`, `is_prepayment = true` | Dr Bank / Cr `Customer Prepayments` (`liability_current`) | Reconciled onto order invoices by `action_reconcile_payments` |
| Sale down payment | `account.move`, `out_invoice`, `is_down_payment = true` | Dr `Accounts Receivable` / Cr `Customer Down Payments` (`liability_current`) | Reconciled like any other AR invoice; its amount is deducted from the final invoice |

`sale.order.action_create_down_payment_invoice` is available on `confirmed` / `done`
orders and takes either an absolute `amount` or a `percent` of the order total:

- `amount` or `percent = order_total * percent / 100`, rounded with `DecimalMath`;
- must be strictly positive and not greater than the order total;
- optional `date` and `ref`, defaulting to the order date and `"Down payment <order name>"`;
- resolves the sale journal and a reconciliable customer down payment account
  (hints: `Customer Down Payment`, `Down Payment`, `Customer Prepayments`, then any
  active reconciliable `liability_current` account for the company);
- creates and immediately posts the down payment invoice, returning `invoice_id` and `amount`.

When `sale.order.action_create_invoice` builds the final customer invoice, it sums all
posted down payment invoices with matching `source_model` / `source_id` through
`AccountInvoiceService.downPaymentTotals` and appends a negative `Down payment deduction`
line on the down payment credit account. Revenue is therefore recognised once on the
full order value, while the final AR invoice only bills the remaining balance.
`AccountPostingService.syncMoveTotals` computes invoice totals from AR/AP lines only,
so the down payment liability line is not counted twice.

HTTP route: `POST /sale/order/<int:id>/create_down_payment` with a JSON body containing
`amount` or `percent`. Form button: `Create Down Payment`.

