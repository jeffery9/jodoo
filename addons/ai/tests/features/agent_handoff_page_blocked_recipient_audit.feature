Feature: Agent Handoff Page blocked recipient override audit
  Delivery is system-mediated to the bound operator. When an agent attempts to
  choose or override a recipient, operator, conversation or external address,
  the delivery is blocked and the blocked attempt is audited without secrets.

  Scenario: Agent recipient and operator override attempts are blocked and audited on the page
    Given a published handoff page created by an agent session for its bound operator
    When the agent attempts to deliver the page to another operator or recipient
    Then the delivery is refused without a descriptor and the page audit trail records a blocked delivery event with Creator identity and no secrets

  Scenario: Agent external address and conversation overrides are blocked and audited on the page
    Given a published handoff page created by an agent session for its bound operator
    When the agent attempts to deliver the page to an external address or conversation
    Then the delivery is refused without a delivery record and the page audit trail records a blocked delivery event naming only the blocked field keys
