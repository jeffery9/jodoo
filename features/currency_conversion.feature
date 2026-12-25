Feature: Currency conversion with date and company scoped rates

  Scenario: Same currency and company currency fallback preserve the amount
    Given a res-enabled runtime with two currencies and one company
    When I convert an amount between the same currency
    Then the amount is unchanged
    When I convert to or from the company currency without a rate row
    Then the company currency rate is one

  Scenario: Rate selection uses the latest effective dated rate
    Given dated rates for a foreign currency
    When I convert on a date between two rate rows
    Then the latest rate on or before that date is applied
    When I convert on a date before the earliest rate row
    Then the currency default rate is used

  Scenario: Company-specific rates override global rates
    Given global and company-specific rates for two companies
    When I convert within the first company
    Then the company-specific rate is applied
    When I convert within the second company
    Then the global rate is applied

  Scenario: Conversion rounds to target currency precision and rejects invalid input
    Given a res-enabled runtime with a foreign currency
    When I convert with rounding enabled or disabled
    Then the rounded result uses the target currency rounding quantum
    When I supply a negative rate, malformed date or unknown currency
    Then the conversion is rejected

  Scenario: RPC currency_convert respects ACL and date scope
    Given a res-enabled RPC server with dated rates and a restricted user
    When I call currency_convert through JSON-RPC
    Then the dated rate is applied for an authorized caller
    When an ACL-restricted user calls currency_convert
    Then the rate table is filtered by access control
