# purchase: P2P purchase orders creating vendor bills directly in account

Feature: purchase order vendor billing

  Scenario: Confirmed purchase order creates and posts one vendor bill
    Given a company with a purchase journal, accounts payable and a confirmed purchase order
    When I invoke action_create_bill and action_post_bill on the purchase order
    Then a posted vendor bill debits expense and credits accounts payable
    And the purchase order records the bill id and posted invoice state

  Scenario: Draft purchase orders and duplicate billing are rejected
    Given a company with a purchase journal, accounts payable and a draft purchase order
    When I attempt to bill the draft order or bill a confirmed order twice
    Then no additional account move is created

  Scenario: Supplier payment and prepayment settle the vendor bill
    Given a company with a bank journal, vendor prepayment account and a confirmed purchase order
    When I register a supplier payment and a prepayment, bill the order and reconcile payments
    Then both payments settle the vendor bill
