# Document management addon: document records, immutable versions, lifecycle
# guards and share links. Content metadata reuses the attachment SHA-1,
# size and MIME derivation rules; all writes go through the caller's Env.

Feature: Document management addon

  Scenario: Document addon installs its models, methods and access rows and withdraws them on uninstall
    Given the document addon package is registered
    When ModuleManager installs it and then uninstalls it
    Then the package depends on hr and document, version, share and official workflow models and their methods are live while installed
    And document management uses hr.org.unit instead of defining its own organization units or members
    And the package declares eight access rows and owned rows are removed on uninstall

  Scenario: Adding versions derives content metadata and preserves earlier versions
    Given a document record in a runtime with the document models
    When I add a text version and then an HTML version
    Then the document advances its version number and current checksum, size and mimetype
    And each version row stores its canonical content and derived metadata
    And the earlier version row keeps its original content and metadata

  Scenario: Rejected version writes leave documents and versions unchanged
    Given a document with one version
    When I add a version with invalid base64 or add a version to an archived document
    Then both writes are rejected and the stored version count and document metadata stay unchanged

  Scenario: Share links resolve active documents and reject revoked or expired tokens
    Given an active document with a share link
    When I resolve the token, revoke it and then create and expire another link
    Then only the live link resolves to the document
    And unknown tokens, revoked links, expired links and past expiry declarations are rejected

  Scenario: Document lifecycle guards activation and archival of versions
    Given a draft document
    When I activate and archive it, then attempt activation, versioning and sharing again
    Then draft becomes active and active becomes archived
    And reactivation, new versions and new shares on the archived document are rejected with unchanged data

  Scenario: Document views, actions, menus and dedicated UX assets serve the document workspace
    Given the document addon package is installed with its data files and web
    When I load document views, window and client actions, menus and declared addon assets
    Then the document kanban view selects the workflow board renderer and the list, form and search views plus window actions cover every document model
    And the document workspace client action and nested menus resolve
    And declared CSS and JavaScript assets are served while tests and traversal paths return 404
    And calling the document draft model method through the web client creates an official draft owned by the caller with an audit record
