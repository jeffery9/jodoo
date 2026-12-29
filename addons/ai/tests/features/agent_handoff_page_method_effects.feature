Feature: Agent Handoff Pages: method-side effects stay inside the page grant

  Scenario: Granted model methods may only perform effects inside the page grant
    Given a published handoff page whose grant allows call and write on allowed partner records and the name field
    When the bound operator invokes granted model methods that write inside and outside the grant
    Then in-grant method writes succeed, while ungranted models, out-of-domain records, ungranted fields and ungranted creates or unlinks fail closed, roll back every write and are audited without leaked values

  Scenario: Granted server actions may only perform effects inside the page grant
    Given a published handoff page whose grant allows a server action plus call and write on allowed partner records and the name field
    When the bound operator runs granted server action scripts that write inside and outside the grant
    Then in-grant server action writes succeed, while scripts touching ungranted models, out-of-domain records or ungranted fields fail closed, roll back every write and are audited without leaked values
