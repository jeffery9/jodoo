Feature: Odoo inheritance and method composition
  _inherits delegates fields to parent records and _inherit chains methods through super

  Background:
    Given a base runtime

  Scenario: Delegated fields read through from the parent record
    When I create a record of "res.users" with:
      | field | value         |
      | login | admin         |
      | name  | Administrator |
      | email | a@example.com |
    Then the last record of "res.users" has "name" equal to "Administrator"
    And the last record of "res.users" has "login" equal to "admin"

  Scenario: Extended method chain applies super
    Given a partner "P1"
    And a sale order "SO1" for partner "P1"
    When I invoke "action_confirm" on the last record of "sale.order"
    Then the last result is "confirmed+"
    And the last record of "sale.order" has "state" equal to "confirmed"
