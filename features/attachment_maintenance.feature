Feature: Attachment delayed cleanup checklist and image auto-resize

  Scenario: Delayed orphan checklist removes stale attachments and unreferenced filestore files
    Given an IR runtime with a filestore and a linked attachment
    When the linked record disappears without cascading
    Then the cleanup checklist lists only the orphaned attachment and unreferenced checksums
    When I run a dry-run cleanup
    Then no rows or files are removed
    When I apply the delayed checklist
    Then the orphan and its filestore file are removed while healthy attachments remain

  Scenario: Oversized images are auto-resized with aspect ratio preserved and metadata refreshed
    Given a PNG image larger than the maximum attachment dimension
    When I create an ir.attachment with the image bytes and a filestore
    Then the stored image dimensions are clamped to the maximum with aspect ratio preserved
    And the checksum, file size and store_fname match the resized bytes
    When I upload a small image or a non-image document
    Then its bytes remain unchanged
