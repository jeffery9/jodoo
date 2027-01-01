# credit_control: three control points before delivery and invoicing —
# prepayment ratio, credit balance (limit - open receivables - open orders), overdue behavior.
# Installed as a separate addon extending sale.order and sale.order.line through _inherit.

Feature: sales order credit control prepayment and ratio

  Scenario: Policy resolution prefers the customer policy over the company fallback
    Given a company with credit control policies for the company and for a customer
    When I evaluate credit control on a confirmed sales order of 100 for that customer
    Then the customer policy is selected with its credit limit and prepayment percent
    And the decision reports order total, open receivables, available credit and required prepayment

  Scenario: A 40 percent down payment invoice satisfies the required ratio and unblocks invoicing
    Given an active credit policy with a 40 percent prepayment ratio and a credit limit of 200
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

  Scenario: Credit balance equals limit minus open receivables minus open orders and a prepayment covering the gap unblocks invoicing
    Given an active credit policy with a 100 credit limit and 10 percent prepayment ratio and an earlier open order of 80
    When I evaluate a 60 confirmed order and register a prepayment covering the credit balance gap
    Then the credit balance is minus 40 and the required prepayment is the gap of 40
    And the projected balance reaches zero and the final invoice is created

  Scenario: Partial fulfillment reduces the open order amount through delivered quantity
    Given an active credit policy with a 100 credit limit and 10 percent ratio and a partially fulfilled earlier order
    When I evaluate a new fully fulfilled 50 sales order and register the 5 ratio prepayment
    Then only the undelivered quantity of the earlier order counts as open orders
    And the new order invoices with credit state pass

  Scenario: Lines marked as not continuing fulfillment are excluded from open orders
    Given an active credit policy with a 100 credit limit and 10 percent ratio and an earlier order with continuing and cancelled lines
    When I evaluate a new 40 sales order and attempt to deliver more than ordered on a line
    Then only the continuing line of the earlier order counts as open orders
    And delivering more than the ordered quantity fails closed

  Scenario: Expected balance diagnostics report credit balance and projected balance after prepayment
    Given an active credit policy with a 120 credit limit and 20 percent prepayment ratio
    When I register a 20 customer prepayment on a 100 confirmed order and create the final invoice
    Then the order records an open orders amount of 100, a credit balance of 20 and a projected balance of 40

  Scenario: Delivery before prepayment is blocked and the remaining deposit unblocks delivery and invoicing
    Given an active credit policy with a 40 percent prepayment ratio and a credit limit of 200
    When I secure 10 on a confirmed 100 order and try to deliver before paying the remaining deposit
    Then delivery fails with a credit control error and no quantity is delivered or diagnosed
    And paying the remaining 30 allows delivery and the final invoice

  Scenario: Delivery requires the credit balance gap to be covered by a prepayment
    Given an active credit policy with a 100 credit limit and 10 percent ratio and an earlier open order of 80
    When I try to deliver a 60 confirmed order and then register a 40 prepayment
    Then delivery fails until the credit balance gap is covered
    And delivery succeeds with a projected balance of zero

  Scenario: Overdue trade receivables block both delivery and invoicing
    Given an active credit policy with block overdue action and a posted invoice due 10 days ago
    When I evaluate and try to deliver and invoice a new confirmed 50 order
    Then the overdue amount is 30 and credit state is overdue_blocked
    And both delivery and invoicing fail without diagnostic writes or delivered quantities

  Scenario: Overdue allow action does not block delivery or invoicing
    Given an active credit policy with allow overdue action and a posted invoice due 10 days ago
    When I deliver and invoice a new confirmed 50 order
    Then delivery and invoicing succeed with overdue state allow and overdue amount 30

  Scenario: Overdue warn action records diagnostics and permits delivery and invoicing
    Given an active credit policy with warn overdue action and a posted invoice due 10 days ago
    When I deliver and invoice a new confirmed 50 order
    Then the order records a warning state with an overdue amount of 30 and overdue state warn

  Scenario: Overdue grace days exclude invoices due within the grace window
    Given an active credit policy with block overdue action and posted invoices due 3 and 10 days ago
    When I set overdue grace days to 5 and then to 15
    Then only 30 is overdue with grace 5 and blocking applies
    And no amount is overdue with grace 15 and delivery succeeds

  Scenario: The invoicing gate rechecks overdue behavior after delivery succeeded
    Given an active credit policy with a 40 percent prepayment ratio and a 200 credit limit
    When I secure 40, deliver a confirmed 100 order and then a posted invoice becomes 10 days overdue
    Then delivery already succeeded but final invoice creation fails with overdue_blocked

  Scenario: Non-finite line quantities or prices cannot corrupt credit evaluation
    Given an active credit policy and a confirmed 100 order
    When I write a non-finite quantity or unit price on its line
    Then the write is rejected and credit evaluation stays finite and allowed
