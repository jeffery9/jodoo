# AI addon UI: chatbox, management console, views, actions and menus over the
# generation-scoped agent runtime models, plus their dedicated browser assets.

Feature: AI chatbox and management console

  Scenario: The ai addon installs its views, actions, menus, chatbox and management console assets with web
    Given the ai addon package is installed with its data files, web and AI contributions
    When I load the AI views, window and client actions, menus and declared addon assets
    Then the agent session kanban view selects the session board renderer and list, form and search views cover every AI model
    And the AI management console and chatbox client actions and nested AI menus resolve
    And declared CSS and JavaScript assets are served while tests and traversal paths return 404
    And the AI management views list and open persisted session and run records

  Scenario: The chatbox backend runs the ai addon skill through JSON-RPC and records the session audit
    Given the ai addon installed with web and an AI-enabled server configuration
    When a chatbox client lists skills and runs the partner_review skill through JSON-RPC
    Then the listed skills carry names, descriptions and tool allowlists without instructions
    And the skill run returns the scripted provider answer and audits the skill and system prompt on the session and run
    And uninstalling the ai addon withdraws its skills and UI data
