Feature: AI addon tools, provider and agent skills

  Scenario: The ai addon contributes its tool, provider and agent skills only while installed
    Given the ai addon package is registered
    When ModuleManager installs it and then uninstalls it
    Then the generation carries partner_count, the scripted provider and the partner skills only while installed
    And the previous generation remains immutable after uninstall

  Scenario: The partner review and partner summary skills run through the contributed provider and audit their instructions
    Given the ai addon installed with partner records and an AI-enabled configuration
    When the partner_review and partner_summary skills are started
    Then the scripted provider calls partner_count on the caller Env and returns its final answer
    And the session and run store each skill name and composed system prompt

  Scenario: Unknown skills and a disabled runtime are rejected without audit rows
    Given the ai addon installed and an unknown skill name or a disabled runtime
    When a skill start is requested
    Then the request is rejected before any provider call or audit row
    And the registered skills remain unchanged
