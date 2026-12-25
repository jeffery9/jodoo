Feature: Webclient attachment upload and download

  Scenario: POST /web/content uploads a linked attachment and GET serves the exact bytes
    Given a running web app with installed web and IR models
    When I POST base64 content to /web/content for a res.partner record
    Then the attachment is created with a safe download URL
    And GET /web/content/<id> returns the original bytes with a sanitized filename

  Scenario: Invalid upload payloads and the attachment SDK module are handled
    Given a running web app with installed web and IR models
    When I POST invalid base64 or a missing name to /web/content
    Then the upload is rejected
    And /web/sdk/attachment.js is served by the web app
