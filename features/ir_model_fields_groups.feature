Feature: ir.model.fields groups_id M2M field-level access control

  Scenario: groups_id on ir.model.fields restricts field access through implied groups
    Given a custom model with a secret field and ir.model.fields.groups_id M2M
    When I assign a sales group to groups_id on the secret field
    Then a user without the group cannot read, write or see that field in fields_get
    And a user with the group or an implied parent group can read and write it
    And superuser bypasses the restriction
