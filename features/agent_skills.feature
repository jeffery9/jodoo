Feature: Generation-scoped agent skills

  Scenario: Declared agent skills are published per generation and hostile or duplicate declarations are rejected
    Given a registry with a declared agent skill and a non-empty tool allowlist
    When the skill is published in a new generation and then rolled back
    Then the registry exposes the skill only in the generation that declared it
    And duplicate names and malformed skill declarations are rejected before publication

  Scenario: A skill run composes its instructions into the system prompt, restricts tools to its allowlist and audits the skill
    Given a published skill declaring partner_count as its only allowed tool and explicit instructions
    When the agent runtime runs that skill and the provider first calls partner_count and then requests a disallowed create tool
    Then the system prompt contains the skill name and instructions and the provider sees only the allowlisted tool
    And the allowed tool executes on the caller Env while the disallowed tool is rejected without creating records
    And the durable session and run store the skill name and composed system prompt

  Scenario: A skill run preserves caller ACL and neutralization gates
    Given a restricted caller Env whose ACL denies creating partners and a neutralized database
    When the agent runtime runs a skill that declares the create tool
    Then the create tool is an ACL error with no partner row and the run keeps the caller uid
    And neutralization rejects the skill run before any provider call or audit row

  Scenario: Unknown skills, unavailable tools, unavailable providers and a disabled runtime are rejected without side effects
    Given published skills referencing a missing tool and a missing provider
    When the runtime starts them with an available provider, an unknown skill name or ai.enabled disabled
    Then every rejection is an IllegalArgumentException before any provider call or audit row
    And the registry generation and stored data stay unchanged

  Scenario: JSON-RPC lists, describes and runs declared agent skills
    Given a published skill with a contributed scripted provider and partner_count tool
    When JSON-RPC calls ai_agent_skill_list, ai_agent_skill_describe and ai_agent_skill_run
    Then the list omits instructions while describe includes them and the run returns a done result
