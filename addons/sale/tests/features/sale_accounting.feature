# sale: O2C sales orders creating customer invoices directly in account

Feature: sale order customer invoicing

  Scenario: Confirmed sales order creates and posts one customer invoice
    Given a company with a sale journal, accounts receivable and a confirmed sales order
    When I invoke action_create_invoice and action_post_invoice on the sales order
    Then a posted customer invoice debits accounts receivable and credits revenue
    And the sales order records the invoice id and posted invoice state

  Scenario: Draft sales orders and duplicate invoicing are rejected
    Given a company with a sale journal, accounts receivable and a draft sales order
    When I attempt to invoice the draft order or invoice a confirmed order twice
    Then no additional account move is created

  Scenario: Customer prepayment partially settles the later customer invoice
    Given a company with a bank journal, customer prepayment account and a confirmed sales order
    When I register a customer prepayment, invoice the order and reconcile payments
    Then the prepayment is posted to Customer Prepayments and reduces the customer invoice residual

  Scenario: Down payment invoice reduces the final invoice and both settle
    Given a confirmed sales order of 100 with a down payment account
    When I create a 40 percent down payment invoice, create the final invoice and reconcile a 100 customer prepayment
    Then the down payment and final invoice both post and settle

  Scenario: Non-finite line quantity or unit price is rejected
    Given a confirmed sales order
    When I create a line with a non-finite quantity or unit price
    Then both hostile lines are rejected
