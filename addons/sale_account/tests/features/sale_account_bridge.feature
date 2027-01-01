# sale_account: O2C bridge from minimal sales documents to accounting entries

Feature: sale_account sales-to-accounting bridge

  Scenario: Confirmed sales order creates and posts one customer invoice through the MethodSpec layer
    Given a company with a sale journal, accounts receivable and a confirmed sales order
    When I invoke action_create_invoice and action_post_invoice on the sales order
    Then a posted customer invoice debits accounts receivable and credits revenue
    And the sales order records the invoice id and posted invoice state

  Scenario: Draft sales orders and duplicate invoicing are rejected
    Given a company with a sale journal, accounts receivable and a draft sales order
    When I attempt to invoice the draft order or invoice a confirmed order twice
    Then no additional account move is created
