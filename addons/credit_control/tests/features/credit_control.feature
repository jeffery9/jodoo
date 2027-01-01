# credit_control: credit control policies requiring prepayment by exact percentage of order total
# Installed as a separate addon extending sale.order through _inherit.

Feature: sales order credit control prepayment and ratio

  Scenario: Policy resolution prefers the customer policy over the company fallback
    Given a company with credit control policies for the company and for a customer
    When I evaluate credit control on a confirmed sales order of 100 for that customer
    Then the customer policy is selected with its credit limit and prepayment percent
    And the decision reports order total, open receivables, available credit and required prepayment

  Scenario: A 40 percent down payment invoice satisfies the required ratio and unblocks invoicing
    Given an active credit policy with a 40 percent prepayment ratio and a credit limit of 50
    When I create a 40 percent down payment invoice on the confirmed 100 sales order and create the final invoice
    Then the down payment invoice posts for 40 with is_down_payment true
    And the final invoice is created with credit state pass and zero shortfall

  Scenario: A posted customer prepayment satisfies the required ratio
    Given an active credit policy with a 30 percent prepayment ratio and a confirmed 100 sales order
    When I register a 30 customer prepayment and create the final invoice
    Then the customer prepayment posts with is_prepayment true and source linked to the order
    And the final invoice is created with credit state pass

  Scenario: Down payment invoice and customer prepayment combine toward the required amount
    Given an active credit policy with a 50 percent prepayment ratio on a confirmed 100 sales order
    When I create a 20 down payment invoice and register a 30 customer prepayment
    Then the credit decision reports a secured amount of 50 and no shortfall
    And the final invoice is created

  Scenario: Shortfall blocks invoicing and posting without creating an invoice or diagnostic write
    Given an active credit policy with a 40 percent prepayment ratio on a confirmed 100 sales order
    When I create a 10 down payment invoice and attempt to create or post the final invoice
    Then both attempts fail with a credit control error naming the required amount
    And no final invoice is created and the order has no credit diagnostic write
    And posted down payment and payment records remain unchanged

  Scenario: Warning enforcement records diagnostics and permits invoicing
    Given an active credit policy with warn enforcement and a 40 percent prepayment ratio
    When I create the invoice for a confirmed 100 sales order without any prepayment
    Then the invoice is created with credit state warn and a shortfall of 40

  Scenario: No policy means no credit control and standard invoicing
    Given a company with no credit control policy and a confirmed sales order
    When I create and post the final invoice
    Then the invoice posts normally with credit state pass and zero required prepayment

  Scenario: Prepayment mode restricts which instrument counts toward the secured amount
    Given an active credit policy with customer_prepayment mode and a 40 percent ratio
    When I create a 40 down payment invoice and attempt to create the final invoice
    Then the down payment invoice does not count toward the secured amount
    And final invoice creation fails with a shortfall of 40

  Scenario: Open receivables include posted down payment invoices and exclude draft and cancelled moves
    Given an active credit policy with a 25 percent ratio and a customer with posted, draft and cancelled invoices
    When I evaluate credit control on a new confirmed sales order
    Then only posted out_invoice residuals including down payment invoices reduce available credit
    And the reported required prepayment is computed from the order total alone

  Scenario: Cross-currency orders convert to company currency before ratio and credit comparison
    Given an active credit policy in USD and a confirmed sales order in EUR
    When I evaluate credit control and register a prepayment in EUR
    Then the order total, required prepayment and secured amount are converted to USD with exact decimal arithmetic
    And the final shortfall is zero in USD
