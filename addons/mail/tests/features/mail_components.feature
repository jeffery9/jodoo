# Mail addon chatter, activity and discuss components: a mail.thread discuss
# channel model, component views/actions/menus/assets and web dispatch for
# posting channel messages and scheduling/completing activities.

Feature: Mail chatter, activity and discuss components

  Scenario: The mail addon installs its chatter, activity and discuss views and assets and withdraws the channel model
    Given the mail addon package is registered with its channel model and assets
    When ModuleManager installs it and then uninstalls it
    Then mail.channel inherits mail.thread while installed and its messages post to mail.message
    And the chatter, activity and discuss views, actions, menus and declared assets are live while installed
    And uninstalling withdraws mail.channel and its rows

  Scenario: Discuss messages and scheduled activities dispatch through the web client
    Given the installed mail addon and a discuss channel created through call_kw
    When I post a channel message and schedule then complete an activity through the web client
    Then the posted mail.message is linked to the channel with its body and subtype
    And the scheduled mail.activity is linked to the channel and its done state persists
    And the chatter, discuss and activity JavaScript and CSS assets are served while tests return 404

  Scenario: Form views of mail.thread models embed chatter and schedule activities
    Given the installed mail addon and a mail.thread record whose form advertises chatter
    When I open the record form and schedule an activity from the embedded chatter
    Then the form embeds the mail.chatter component instead of legacy chatter markup
    And the embedded chatter renders sanitized messages, followers and planned activities
    And scheduling calls activity_schedule for that record and closes the schedule form

  Scenario: Mail activities follow Odoo deadline urgency, type defaults and Mark Done feedback
    Given the installed mail addon and its client assets
    When I mark a scheduled activity done with feedback through action_feedback
    Then the activity state is done and the feedback note is posted on the target thread
    And activity cards show overdue, today and future deadline badges with type icons
    And selecting an activity type defaults the summary and deadline while Mark Done opens a feedback note

  Scenario: Mail thread chatter follows Odoo log note, send message and follow semantics
    Given the installed mail addon and its client assets
    When I post a note and a discussion through message_post and toggle my follower state
    Then notes use the mail.mt_note subtype while discussions use mail.mt_comment
    And message_is_follower reflects the current partner and message_subscribe defaults to it
    And the chatter composer offers Log note and Send message with subtype badges and a Follow toggle

  Scenario: Chatter messages display sender, date and time and message type
    Given the installed mail addon and a posted message with an author and date
    When the chatter renders its message timeline
    Then every chatter message shows the sender, the formatted date and time, and its message type

  Scenario: Chatter header exposes a Schedule Activity entry
    Given the installed mail addon and a chatter opened on a record
    When I click the Schedule Activity entry in the chatter header
    Then the activity schedule form opens for that record

  Scenario: Chatter UI follows Odoo 20 topbar, composer, thread and activity layout
    Given the installed mail addon and a chatter opened on a record
    When I render the chatter from its QWeb templates and stylesheet
    Then the topbar exposes Odoo Log note, Send message, Schedule activity and Follow controls
    And the composer uses o_composer with a mode-specific send button and placeholder
    And messages render as o_thread_message entries with avatar, date, author and content
    And planned activities render as o_activity_card entries with type icon and deadline badge

  Scenario: Chatter composer writes rich HTML messages with formatting and sanitization
    Given the installed mail addon and a chatter opened on a record
    When I compose a message with HTML formatting in the chatter composer
    Then the contenteditable field offers bold, italic, underline, list and link formatting
    And submitted HTML is sanitized before message_post stores it on the thread
