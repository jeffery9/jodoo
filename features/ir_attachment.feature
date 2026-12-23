Feature: ir.attachment attachment management
  Odoo links binary files and URLs to any document through ir.attachment.
  The core provides a declarative attachment model with server-maintained
  content-derived fields, self-reference protection, access tokens and
  content-based deduplication, backed by the generic Store.

  Scenario: ir.attachment is declared and projected into ir.model
    Given an IR-enabled runtime with a store
    Then ir.attachment is registered with required name and binary default type
    And ir.attachment has an ir.model row

  Scenario: Binary content derives size, SHA-1 checksum, mimetype and indexed text
    Given an IR-enabled runtime with a store
    When I create a binary attachment named report.txt with base64 content of "hello world"
    Then file_size is 11
    And checksum is the 40-character SHA-1 of the decoded bytes
    And mimetype is text/plain
    And index_content contains "hello world"

  Scenario: Non-text content has no index and unknown extensions fall back to octet-stream
    Given an IR-enabled runtime with a store
    When I create a binary attachment named blob.unknownext with base64 content of "hello world"
    Then mimetype is application/octet-stream
    And index_content is empty

  Scenario: HTML and XML content is downgraded to text/plain
    Given an IR-enabled runtime with a store
    When I create a binary attachment named page.html with base64 content of "<h1>hi</h1>"
    Then mimetype is text/plain
    And index_content contains "h1"

  Scenario: Read-only derived fields are recomputed and client checksum and size are ignored
    Given an IR-enabled runtime with a store
    When I create an attachment with client-supplied checksum "fake" and file_size 999
    Then checksum is the SHA-1 of the actual content
    And file_size is the actual byte length
    And writing checksum directly leaves the derived checksum unchanged

  Scenario: URL attachment requires a bounded url and binary attachment has empty-content checksum
    Given an IR-enabled runtime with a store
    When I create a url attachment without a url or with a url longer than 1024 characters
    Then both creates are rejected
    When I create a binary attachment named empty.txt without datas
    Then file_size is 0 and checksum is the SHA-1 of empty bytes

  Scenario: Conflicting datas and db_datas or invalid base64 are rejected
    Given an IR-enabled runtime with a store
    When I create an attachment with different datas and db_datas or with invalid base64
    Then both creates are rejected
    When I create an attachment with only db_datas
    Then datas and db_datas hold the same normalized content

  Scenario: An attachment cannot reference itself and failure leaves generation unchanged
    Given an IR-enabled runtime with a store
    When I create an attachment and point its res_id to itself
    Then the write is rejected and generation is unchanged
    And the original attachment row remains intact

  Scenario: res_model and res_id linkage computes res_name and rejects dangling targets
    Given an IR-enabled runtime with a store and a res.partner named Acme
    When I create an attachment linked to that partner with datas
    Then res_name is Acme
    When I create an attachment with a missing res_id or a res_id without res_model
    Then both creates are rejected

  Scenario: generate_access_token creates and reuses a UUID token
    Given an IR-enabled runtime with a store
    When I call generate_access_token twice on an attachment
    Then both calls return the same non-empty token

  Scenario: create_unique reuses an attachment with the same checksum, size and mimetype
    Given an IR-enabled runtime with a store
    When I call create_unique twice with identical content and name
    Then both calls return the same attachment id
    And only one attachment row exists

  Scenario: JSON-RPC and admin endpoints expose ir.attachment and its semantic methods
    Given an IR-enabled RPC server with attached store
    When I request get_ir_models on /admin and search_read plus generate_access_token on /jsonrpc
    Then both responses contain ir.attachment and a generated token

  Scenario: res.company extension adds company_id when res models are loaded
    Given a runtime with res models and a res.company
    When I create an attachment with company_id set to that company
    Then company_id points to the company
    And deleting the company sets company_id to null

  Scenario: ir.attachment declarations survive meta_reload
    Given a meta-enabled runtime with IR
    When I sync meta models and reload declarations
    Then ir.attachment is still registered with its derived fields
