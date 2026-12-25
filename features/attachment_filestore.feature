Feature: Attachment filestore and HTTP content serving

  Scenario: Content-addressed filestore shards, deduplicates and collects unreferenced files
    Given a temporary attachment filestore root
    When I store the same content twice
    Then one SHA-1 sharded file exists
    And hostile checksums are rejected
    When I collect garbage with no referenced checksums
    Then the unreferenced file is removed

  Scenario: Attachment upload writes to the filestore and /web/content serves the bytes
    Given an IR-enabled web runtime with an attachment filestore
    When I upload a text attachment through AttachmentServing
    Then store_fname and checksum are set to its SHA-1 digest
    And /web/content serves the exact bytes with safe headers

  Scenario: Public and access-token links serve content to anonymous callers
    Given an IR-enabled web runtime with a private attachment and a token attachment
    When I request the private attachment anonymously
    Then the response is forbidden
    When I request the token attachment with its access token anonymously
    Then the content is served with the exact bytes

  Scenario: ACL filters private attachments and linked record visibility
    Given an IR-enabled web runtime with ACL-enabled users and a private attachment
    When the owning user requests the content
    Then the content is served
    When another user without read access requests the content
    Then the response is forbidden

  Scenario: Download headers sanitize hostile filenames and active content is downgraded
    Given an IR-enabled web runtime with a filestore
    When I upload an attachment with a hostile filename and HTML content
    Then the served mimetype is text/plain and the download filename is sanitized
