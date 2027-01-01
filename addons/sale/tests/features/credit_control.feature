# sale: credit control policy requiring prepayment by exact percentage of order total
# Design specification only; no implementation or registered BDD cases yet.

Feature: sales order credit control prepayment and ratio

  Scenario: Policy resolution prefers the customer policy over the company fallback
    Given a company with credit control policies for the company and for a customer
    When I evaluate credit control on a sales order of 100 for that customer
    Then the customer policy is selected with its credit limit and prepayment percent
    And the decision reports order total, open receivables, available credit and required prepayment

  Scenario: A 40 percent down payment invoice satisfies the required ratio and unblocks confirmation
    Given an active credit policy with a 40 percent prepayment ratio and a credit limit of 50
    When I create a 40 percent down payment invoice on the draft sales order and confirm it
    Then the down payment invoice posts for 40 with is_down_payment true
    And the sales order confirms with credit state pass and zero shortfall

  Scenario: A posted customer prepayment satisfies the required ratio
    Given an active credit policy with a 30 percent prepayment ratio and a 100 sales order
    When I register a 30 customer prepayment on the draft order and confirm it
    Then the customer prepayment posts with is_prepayment true and source linked to the order
    And the sales order confirms with credit state pass

  Scenario: Down payment invoice and customer prepayment combine toward the required amount
    Given an active credit policy with a 50 percent prepayment ratio on a 100 sales order
    When I create a 20 down payment invoice and register a 30 customer prepayment on the draft order
    Then the secured amount is 50 and the sales order confirms without shortfall

  Scenario: Shortfall blocks confirmation and leaves the order draft
    Given an active credit policy with a 40 percent prepayment ratio on a 100 sales order
    When I create a 10 down payment invoice and attempt to confirm the order
    Then confirmation fails with a credit control error naming the required amount
    And the order stays in draft with no credit diagnostic write

  Scenario: Warning enforcement records diagnostics and permits confirmation
    Given an active credit policy with warn enforcement and a 40 percent prepayment ratio
    When I confirm a 100 sales order without any prepayment
    Then the order confirms with credit state warn and a shortfall of 40

  Scenario: Draft orders accept prepayment only when a credit policy requires one
    Given a company with no credit policy and a draft sales order
    When I attempt to create a down payment invoice or register a customer prepayment on the draft order
    Then both attempts fail and no account move or payment is created

  Scenario: Prepayment mode restricts which instrument counts toward the secured amount
    Given an active credit policy with customer_prepayment mode and a 40 percent ratio
    When I create a 40 down payment invoice and attempt to confirm the order
    Then the down payment invoice does not count toward the secured amount
    And confirmation fails with a shortfall of 40

  Scenario: Open receivables include posted down payment invoices and exclude draft and cancelled moves
    Given an active credit policy with a 25 percent ratio and a customer with posted, draft and cancelled invoices
    When I evaluate credit control on a new sales order
    Then only posted out_invoice residuals including down payment invoices reduce available credit
    And the reported required prepayment is computed from the order total alone

  Scenario: Cross-currency orders convert to company currency before ratio and credit comparison
    Given an active credit policy in USD and a sales order in EUR
    When I evaluate credit control and register a prepayment in EUR
    Then the order total, required prepayment and secured amount are converted to USD with exact decimal arithmetic
    And the final shortfall is zero in USD
