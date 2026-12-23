Feature: Meta model and record-driven evolution
  ir.model, ir.model.fields and ir.model.constraint are queryable records that drive registry generations

  Background:
    Given a meta-enabled runtime

  Scenario: Define a model through ir.model records
    When I define model "x.ticket" through ir.model with fields:
      | name  | ttype   |
      | title | char    |
      | qty   | integer |
    Then the generation is 2
    And the model "x.ticket" has field "title" of type "char"
    And the model "x.ticket" has field "qty" of type "integer"

  Scenario: Add a field through ir.model.fields
    When I define model "x.ticket" through ir.model with fields:
      | name  | ttype |
      | title | char  |
    And I add field "x_flag" through ir.model.fields to "x.ticket"
    Then the generation is 3
    And the model "x.ticket" has field "x_flag" of type "char"

  Scenario: Reject a duplicated model declaration
    When I define model "x.ticket" through ir.model with fields:
      | name  | ttype |
      | title | char  |
    And I attempt to define model "x.ticket" through ir.model with fields:
      | name | ttype |
      | note | text  |
    Then the operation fails with "already exists"
    And the generation is 2

  Scenario: Base declarations are immutable through meta records
    Then I cannot unlink or rewrite the "base" declaration of "res.partner"
