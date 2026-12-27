# Official document lifecycle on the document addon: drafting, review
# circulation, publication, distribution to organization units, audit trail,
# access scope control and retained attachment upload/share basics.

Feature: Official document workflow and access scope

  Scenario: Drafting an official document stores an initial version and audit trace
    Given organization units and users in the document runtime
    When an owner drafts an official document with content
    Then the document is official in draft workflow state with its version and derived metadata
    And the audit trail records the draft and the initial version with the owner actor

  Scenario: Submitting a draft creates review tasks and all approvals complete the round
    Given a drafted official document and two reviewers
    When the owner submits the document for review and both reviewers approve
    Then one pending review row per reviewer is created in round one
    And the workbook stays reviewing after the first approval and becomes approved after the second
    And each decision and the final approval are audited

  Scenario: A rejected review returns the document and a new review round can start
    Given a drafted official document submitted to a reviewer
    When the reviewer rejects with an opinion and the owner submits a new version to a new round
    Then the rejected review keeps its opinion and the document enters rejected state
    And the new round creates a fresh pending review and approving it completes the document
    And the audit trail keeps both the rejection and the later approval

  Scenario: Publishing an approved document distributes it to the selected organization units
    Given an approved official document and two hr organization units
    When the owner publishes it to both units and then attempts invalid publications
    Then one pending distribution row per unit is created and the document becomes published with today's date
    And republishing, publishing without units, publishing to unknown or archived units and publishing an unapproved document are rejected
    And publication and each unit distribution are audited

  Scenario: Distribution executes through the target organization unit with audited transitions
    Given a published document distributed to a department
    When a member of that department receives, executes and completes the distribution
    Then the distribution advances pending, received, executing and completed with notes
    And each transition is audited with the member actor
    And an outsider or an invalid transition is rejected without changing state

  Scenario: Access scope controls document and share visibility across the hr organization tree
    Given a document owned by an hr unit member with unit scope and descendant and sibling hr organization units
    When the owner changes scope, grants and revokes access and resolves a share token for several users
    Then unit scope reaches the author unit descendants but not sibling units
    And explicit user or unit grants and restricted/private/public scopes determine read access over hr.org.unit
    And share token resolution obeys the same access checks

  Scenario: Basic attachment upload and share remain available and link to documents
    Given a drafted official document and an uploaded attachment with an access token
    When the owner links the attachment to the document and resolves its token
    Then the link and token resolution return the original bytes
    And linking the attachment is audited on the document
