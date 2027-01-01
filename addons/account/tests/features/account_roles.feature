# Roles and implied group hierarchy for account, sale and purchase

Feature: Accounting, sales and purchase user groups

  Scenario: Accounting roles form a read-only, accountant, manager implied chain
    Given the account, sale and purchase addons are installed
    Then accounting defines Financial Read-only, Accountant and Accounting Manager groups
    And Accounting Manager implies Accountant which implies Financial Read-only

  Scenario: Sales and purchase roles form their own implied chains without cross-module implications
    Given the account, sale and purchase addons are installed
    Then sales defines Sales Read-only, Salesperson and Sales Manager groups
    And purchase defines Purchase Read-only, Purchaser and Purchase Manager groups
    And no sales or purchase group implies an accounting group
    And every group is bound to a privilege with an ordered sequence
