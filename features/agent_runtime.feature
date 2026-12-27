Feature: Built-in LLM-agnostic agent runtime

  Scenario: Agent runtime is disabled by default and validated
    Given default server configuration
    When I request an agent model provider
    Then the runtime refuses to start without ai.enabled and an endpoint

  Scenario: Bounded agent loop executes allowlisted tools and persists a transcript through Env
    Given a deterministic fake model provider and a registry with res.partner
    When the provider requests search_read then returns a final answer
    Then the tool executes on the caller Env and the transcript stores each role

  Scenario: Tool allowlist, ACL and provider errors are surfaced without bypass
    Given a deterministic fake model provider
    When the provider calls an unknown tool or an ACL-denied model
    Then the error is recorded as a tool result with no sudo bypass
    When the provider itself fails
    Then the run ends in error state with the message persisted

  Scenario: Iteration and timeout bounds stop the agent loop
    Given a provider that never finishes
    When the iteration bound is reached
    Then the run stops with max_iterations state
    When the provider exceeds the run deadline
    Then the run stops with timeout state

  Scenario: OpenAI-compatible provider parses tool calls over loopback HTTP
    Given a local loopback /chat/completions endpoint
    When the OpenAI-compatible provider completes a request
    Then tool calls and text content are parsed from the response

  Scenario: OpenAI-compatible provider round-trips tool call ids on the wire
    Given a local loopback /chat/completions endpoint and a scripted tool call
    When the provider completes a request carrying an assistant tool call and a tool result
    Then the wire includes tool_calls with the call id and tool_call_id on the result turn

  Scenario: search_read applies nested domains without flattening them
    Given a registry with res.partner rows and a scripted tool call
    When the agent calls search_read with a nested equality domain
    Then only the matching row is returned and no invalid domain term is reported

  Scenario: Addon AI contributions are published per generation and withdrawn on uninstall
    Given an addon contributing one AI tool, one AI provider and agent skills
    When the addon is installed and then uninstalled
    Then the registry generation carries the contributions only while installed

  Scenario: An addon provider and tool are used by the agent runtime without bypass
    Given an installed addon contributing a scripted provider and a read-only AI tool
    When the agent runtime starts a run that calls the contributed tool
    Then the contributed provider is used, the tool executes on the caller Env and the transcript is persisted

  Scenario: Hostile AI contributions cannot shadow built-in tools or return alien providers
    Given an addon contributing duplicate or conflicting names and a factory returning a non-provider
    When contributions are published or the provider is resolved
    Then every attempt is rejected without changing the generation

  Scenario: Contributed tool writes roll back while the durable session and transcript persist
    Given a published addon AI tool that creates a partner and a caller Env with an open transaction
    When the agent run calls the tool and the caller rolls its transaction back
    Then the business row rolls back while the session, run and transcript persist with a rolled_back marker

  Scenario: A failing contributed tool stays a tool result so the surrounding transaction can commit
    Given a published addon AI tool that raises and a caller Env with an open transaction
    When the agent run calls the tool and the caller commits
    Then the run pauses for human takeover with an error tool result and a persisted transcript

  Scenario: The AI API key appears only in the Authorization header
    Given a loopback chat completions endpoint and a configuration with an API key
    When an agent run completes through the OpenAI-compatible provider
    Then the key is in the header only and absent from the request body, transcript and error output

  Scenario: A rolled-back registry generation restores the previous AI contribution table
    Given a registry with published addon AI contributions
    When the module publish is rolled back to the previous generation
    Then the AI contribution table is withdrawn while the pinned generation stays immutable

  Scenario: Neutralization blocks agent egress for a restricted caller and a named addon provider
    Given an installed addon contributing a scripted provider and a neutralized database
    When a restricted user starts a run through the named provider
    Then the egress gate throws before any provider call or audit row
    And clearing neutralization lets the same run finish with the caller's ACL intact

  Scenario: AI tools keep the caller ACL when the Env passed through a sudo view
    Given an ACL-protected partner model and a deterministic provider requesting create
    When the restricted caller Env is derived from a sudo view
    Then the create tool result is an ACL error and no partner row is created

  Scenario: Agent tool calls keep the identity resolved from a bearer token
    Given an rpc-scoped token for a restricted user and an ACL-protected partner model
    When the token uid builds the caller Env and a scripted provider requests create
    Then the tool result is an ACL error, no partner row is created and the run audit stores the token uid
