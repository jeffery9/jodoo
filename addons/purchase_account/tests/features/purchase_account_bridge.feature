# purchase_account: P2P bridge from minimal purchase documents to accounting entries

Feature: purchase_account purchase-to-accounting bridge

  Scenario: Confirmed purchase order creates and posts one vendor bill through the MethodSpec layer
    Given a company with a purchase journal, accounts payable and a confirmed purchase order
    When I invoke action_create_bill and action_post_bill on the purchase order
    Then a posted vendor bill debits expense and credits accounts payable
    And the purchase order records the bill id and posted invoice state

  Scenario: Draft purchase orders and duplicate billing are rejected
    Given a company with a purchase journal, accounts payable and a draft purchase order
    When I attempt to bill the draft order or bill a confirmed order twice
    Then no additional account move is created
