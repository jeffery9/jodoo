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
