Feature: Odoo-style realtime notification bus
  Scenario: bus.bus stores ordered channel messages and poll honors last and limit
    Given a bus service with res users and partners registered
    When I send messages on database and user channels
    Then poll returns only authorized channel messages in id order honoring last and limit

  Scenario: Channel authorization denies cross-user and cross-partner subscriptions
    Given two users with distinct partners and a global database channel
    When a user requests another user channel, another partner channel or an unknown channel
    Then poll and sendMessage reject the request with a security error
    And the user's own user channel, own partner channel and the database channel remain authorized

  Scenario: send_notification targets each user channel with one notification
    Given two users and a superuser caller
    When I send a notification to both users
    Then each user polls only their own notification
    And a non-superuser is denied when notifying another user

  Scenario: Env.write and chatter posting emit automatic bus notifications with undo rollback
    Given a bus-enabled runtime with a mail.thread model and followers
    When I write tracked values and post a chatter message
    Then record_update notifications reach the author and follower channels
    And skip_automation suppresses notifications and an aborted transaction removes its bus rows

  Scenario: bus.send_notification RPC routes notifications to authorized user channels
    Given a running RPC server with bus enabled
    When bus.send_notification is called for a user channel
    Then only that user polls the notification
    And a non-superuser is denied when notifying another user

  Scenario: Local subscribers and peer-process signals fan out without cross-user leakage
    Given two bus services sharing one store and an in-memory cross-process signal
    When the first service sends a notification and its signal reaches the second service
    Then authorized subscribers on the second service receive the message
    And subscribers bound to another uid or unsubscribed channels receive nothing

  Scenario: Long-polling waits for a notification and enforces session and channel authorization
    Given a running JodooServer with bus enabled and user authentication
    When a client polls with a timeout while another thread posts a notification
    Then the long poll returns the new message
    And an unauthorized channel returns 403 and a missing session returns 401

  Scenario: WebSocket handshake, subscribe, notify, ping and close follow RFC 6455
    Given a running JodooServer with bus enabled and an authenticated WebSocket client
    When the client subscribes to its own channel and receives a notification
    Then a message event arrives over the WebSocket
    And client ping receives pong and close terminates the connection

  Scenario: Hostile WebSocket handshakes and frames are rejected
    Given a running JodooServer with bus enabled and maxFrameBytes 128
    When a client sends an invalid handshake, an unmasked frame or an oversized frame
    Then the handshake is rejected with HTTP 400 or 401 and hostile frames close the connection

  Scenario: Realtime transport stays disabled by default
    Given a JodooServer created with default configuration
    Then busPort is 0 and longpolling poll returns 404
