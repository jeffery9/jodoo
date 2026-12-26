Feature: Indentation-free server action scripting
  As a SolidCraft application author
  I want explicit-brace Python-like server action blocks with a language-neutral SPI
  So that generated code and browser text areas are not fragile to column alignment

  Scenario: Explicit-brace blocks support nested conditionals, loops, functions and whitespace independence
    Given a server action with code_lang jodoo-brace
    When it executes a brace block with nested if/elif/else, for, while, def and single-line forms
    Then the return value matches the equivalent indentation-based logic regardless of indentation
    And try/except handles validation errors without swallowing ACL or neutralization errors

  Scenario: Logical and/or short-circuit and static validation match the executor grammar
    Given brace and legacy code blocks with and/or expressions and malformed definitions
    When they are validated and executed
    Then short-circuit avoids evaluating the right operand when unnecessary
    And static validation rejects unknown variables, missing braces and unsupported Python syntax with a migration diagnostic

  Scenario: Budgets, ACL, language dispatch, legacy coexistence and neutralization are enforced
    Given registered server action languages and an active neutralized flag
    When scripts exceed step/loop limits, run as a restricted user or use an unknown language
    Then budgets and Env ACL apply equally to brace and legacy languages
    And compiled handlers and legacy indentation blocks keep working
    And neutralization blocks script execution

  Scenario: Hostile expressions cannot reach host classes, reflection or unknown methods
    Given registered server action languages and a brace executor
    When brace code targets Java classes, unknown env/model methods, unknown members and injected functions
    Then static validation or the executor rejects every attempt
    And whitelisted ORM calls still work and no host class or reflection result is returned
