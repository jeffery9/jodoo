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
base + web
    |                 |
    v                 v
 account            sale, purchase       (independent: none depends on the other)
    ^                 ^
    |                 |
    +--- sale_account ---+        depends = ["sale", "account"]
    +--- purchase_account-+       depends = ["purchase", "account"]
```

`account`, `sale`, `purchase`, `sale_account` and `purchase_account` are opt-in
(`auto_install = false`) so existing addon test runtimes are unaffected. Business
documents live in `sale` and `purchase` with no accounting dependency; the bridge
addons inject `action_create_invoice` / `action_post_invoice` onto `sale.order` and
`action_create_bill` / `action_post_bill` onto `purchase.order` via Odoo-style
`AddonCode.MethodSpec`, plus HTTP routes under `/sale_account/` and `/purchase_account/`.
Integration always flows from the business document into `account.move`;
`account` never reads `sale.order` or `purchase.order` models (ACC-SPEC-001 §13.1).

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

### `sale` / `purchase` and bridge addons

`sale` provides minimal `sale.order` / `sale.order.line` and `purchase` provides
`purchase.order` / `purchase.order.line` with partner, currency, lines
(description, account, quantity, unit price, tax, analytic distribution) and
`action_confirm` / `action_done` / `action_cancel`. Neither depends on `account`.

`sale_account` (`depends = ["sale", "account"]`) and `purchase_account`
(`depends = ["purchase", "account"]`) are pure integration bridges: they add
`action_create_invoice` / `action_post_invoice` and `action_create_bill` /
`action_post_bill` to the order models via `AddonCode.MethodSpec`, expose HTTP
routes, and call `AccountInvoiceService.createFromOrder` and
`AccountPostingService.post`. Traceability uses `source_model` / `source_id` on
`account.move` and `account.move.line`.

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
`addons/sale_account/tests/features/sale_account_bridge.feature`,
`addons/purchase_account/tests/features/purchase_account_bridge.feature`.

BDD Java suites:
`addons/account/tests/java/jodoo/addons/account/AccountMvpBddTest.java`,
`addons/sale_account/tests/java/jodoo/addons/sale_account/SaleAccountBridgeBddTest.java`,
`addons/purchase_account/tests/java/jodoo/addons/purchase_account/PurchaseAccountBridgeBddTest.java`.
