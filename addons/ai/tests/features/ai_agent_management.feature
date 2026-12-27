Feature: AI agent definitions and skill management

  Scenario: The ai addon configures management views, actions and menus for agent definitions and skills
    Given the ai addon package is installed with web
    When I load the agent definition and skill views, actions, menus and save records through the webclient
    Then list, form and search views expose every definition and skill field
    And window actions and nested AI menus resolve for both management screens
    And valid records are created and updated while duplicate or invalid records are rejected

  Scenario: Managed agent definitions and skills validate records and drive the runtime
    Given the ai addon installed with persisted agent definitions and skills
    When the runtime resolves and runs the active managed agent and skill
    Then the managed skill is listed without instructions and describes and runs with its audit prompt
    And the managed agent role resolves and provisions its dedicated agent user
    And inactive records are hidden from the runtime and duplicates are rejected before any stored write

  Scenario: Uninstalling the ai addon withdraws managed definitions, skills and agent users
    Given the ai addon installed with active managed definitions, skills and a provisioned agent user
    When the ai addon is uninstalled and stale agent principals are withdrawn
    Then the addon-owned definition and skill models and their UI data are withdrawn
    And the runtime returns to the generation-contributed skills and roles without stored definitions
    And the stale agent user principal is removed
