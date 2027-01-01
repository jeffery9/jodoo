# Account MVP: double-entry core, O2C/P2P, reconciliation, analytic accounting and reports
# Implements ACC-SPEC-001 acceptance scenarios T-001..T-020 on the jodoo Java/JDM runtime.

Feature: Account MVP financial accounting and analytic accounting

  Scenario: Chart of accounts, journals, taxes and balanced journal posting
    Given an accounting runtime with a chart of accounts, journals and a tax
    When I post a balanced journal entry and reject unbalanced or posted-edit attempts
    Then debit equals credit in company currency and tax lines carry the mapped tax account
    And lock dates block posting before the locked date

  Scenario: Sales order creates customer invoice with revenue and tax entries
    Given an accounting runtime with a confirmed sales order
    When I create and post its customer invoice
    Then the posted entry debits accounts receivable and credits revenue and output tax
    And the invoice links back to the sales order through source document fields

  Scenario: Purchase order creates vendor bill with expense and tax entries
    Given an accounting runtime with a confirmed purchase order
    When I create and post its vendor bill
    Then the posted entry debits expense and input tax and credits accounts payable
    And the bill links back to the purchase order through source document fields

  Scenario: Customer payment settles one or more invoices partially or fully
    Given an accounting runtime with posted customer invoices
    When I register customer payments and reconcile them against invoices
    Then outstanding receipts are cleared by bank reconciliation and each invoice residual equals invoice total minus reconciled amount
    And one payment can settle several invoices and one invoice can receive several payments

  Scenario: Vendor payment settles one or more bills and supports prepayment
    Given an accounting runtime with posted vendor bills
    When I register vendor payments, prepayments and reconcile them
    Then outstanding payments are cleared and residuals match the reconciled amounts

  Scenario: Bank statements, duplicate detection and non-invoice transactions
    Given an accounting runtime with a bank journal and statement lines
    When I import statement lines, detect duplicates and reconcile payments, invoices and bank charges
    Then duplicate external references are rejected and unidentified lines stay pending
    And bank charges create their own expense entry instead of being discarded

  Scenario: Reconciliation reversal, write-off and multi-currency exchange difference
    Given an accounting runtime with a foreign-currency invoice and a payment at a different rate
    When I reconcile, reverse reconciliation and apply a write-off
    Then exchange difference is posted as a separate journal line and reversal restores the original residuals
    And write-off is backed by a balanced journal entry

  Scenario: Analytic plans, distribution validation and business propagation
    Given an accounting runtime with cost center and profit center plans
    When I post an invoice carrying analytic distribution and query analytic lines
    Then distribution percentages must sum to 100 per plan and analytic lines split the amount exactly
    And cost center expense and profit center revenue report the allocated amounts

  Scenario: General ledger, trial balance, balance sheet and profit and loss
    Given an accounting runtime with posted invoices, payments and bank settlements
    When I generate the general ledger, trial balance, balance sheet and profit and loss
    Then trial balance debits equal credits and balance sheet assets equal liabilities plus equity
    And profit and loss equals posted income minus expense and every report line drills down to journal items

  Scenario: Aged receivable, aged payable and analytic reports match unsettled balances
    Given an accounting runtime with partially settled invoices and bills
    When I generate aged receivable, aged payable and analytic reports
    Then aged totals equal the unreconciled residuals and analytic totals equal analytic line sums
