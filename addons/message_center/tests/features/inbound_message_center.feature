# Inbound message management center: channel-agnostic inbox over email, SMS
# and HTTP inbound messages, linked business records on open, and access
# scopes/grants over hr organization units and users.

Feature: Inbound message management center

  Scenario: The message_center addon installs its inbound access extension, grant model and access row and withdraws them on uninstall
    Given the message_center addon package is registered
    When ModuleManager installs it and then uninstalls it
    Then mail.inbound.message exposes owner, unit and access scope fields while installed
    And the inbound access grant model and its single access row are live
    And uninstall withdraws the extension fields and access rows while inbound messages survive

  Scenario: Email, SMS and HTTP inbound messages are listed in one center with channel filtering and safe summaries
    Given inbound email, SMS and HTTP messages in the runtime
    When the message center lists all messages and filters by channel, state and limit
    Then all three messages appear once with their channel, sender, subject and state
    And summaries omit body, metadata and recipients while opening returns the message body

  Scenario: Opening a message shows its linked business document with record access checks
    Given inbound messages routed to readable, forbidden and removed business tickets
    When the owner opens each message
    Then a readable linked ticket shows its model, id and name
    And a forbidden linked ticket is marked inaccessible without leaking its name
    And a removed linked ticket is marked missing

  Scenario: Message access scopes, unit assignment and grants control listing and opening
    Given users in related organization units and a private inbound message owned by one user
    When the owner assigns a unit, changes the scope and grants or revokes unit and user access
    Then only users allowed by the scope or grants can list or open the message
    And invalid scopes, levels, targets and clearing a unit under unit scope are rejected
    And non-managers cannot change scope, unit, owner or grants

  Scenario: Ownership transfer and manage grants delegate message control
    Given a private inbound message owned by one user with a manage grant for another user
    When the owner transfers ownership to a third user and the new owner revokes the manage grant
    Then the manage grantee can open, list and delegate access before revocation
    And the previous owner is denied until the new owner grants access
    And the revoked manage grantee and invalid owner assignments are rejected

  Scenario: Message center views, actions, menus and dedicated UX assets serve the inbox
    Given the message_center addon package is installed with its data files and web
    When I load message center views, window and client actions, menus and declared addon assets
    Then the inbound message kanban view selects the inbox board renderer and the list, form and search views plus window actions cover inbound messages and access grants
    And the message center inbox client action and nested menus resolve
    And declared CSS and JavaScript assets are served while tests and traversal paths return 404
    And calling center_list and open_message model methods through the web client lists safe summaries and opens the message body
