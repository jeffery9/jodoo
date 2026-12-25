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
