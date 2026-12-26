Feature: First-class internal agent users and message-only inbound routing

  Scenario: A signed external message routes to the declared internal agent with a dedicated user identity
    Given a published generation-scoped agent role and a signed webhook channel
    When an external agent sends a signed message
    Then the message routes to the internal agent user with an audited run, envelope id and message-level acknowledgement

  Scenario: Duplicate envelope ids are idempotent and unroutable or hostile messages dead-letter
    Given an internal agent role and a registered inbound router
    When the same envelope id is routed twice
    Then only one run and one durable session are created
    When an unroutable or forged-identity envelope is routed
    Then it dead-letters with unchanged generation and data

  Scenario: The outside sender cannot invoke tools or bypass agent and delegator ACL intersection
    Given an internal agent role restricted to an allowlist of tools
    When an external message tries to forge a uid or request a tool call
    Then no tool catalog is exposed and no business write occurs
    When the agent user or the delegating human lacks write access
    Then the delegated write is denied without sudo elevation

  Scenario: Ambiguous or failing internal agent runs dead-letter or pause for human handoff
    Given two overlapping agent roles or a failing provider
    When an ambiguous or failing message is routed
    Then ambiguous messages dead-letter and failing runs pause for human handoff with a message-level acknowledgement

  Scenario: Uninstalling the role addon withdraws its agent user and routing
    Given an installed agent role with a provisioned agent user
    When the role contribution is withdrawn in a new generation
    Then the dedicated agent user is removed and subsequent messages dead-letter

  Scenario: Host webhook composition installs the internal agent router when ai.enabled
    Given a host webhook composition with ai.enabled
    When an unroutable inbound message is ingested through the composed message service
    Then the production router dead-letters it without external egress
