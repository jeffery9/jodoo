# R42 identity-scoped, revocable API credentials for agents and integrations.
# Tokens belong to res.users; hr.employee.user_id is the only employee/user bridge.
# Only a hash is persisted; the plaintext secret is returned once at issuance.

Feature: Identity-scoped access tokens
  As a jodoo operator exposing the JSON-RPC and admin APIs to agents
  I want revocable, expiring, scope-bound bearer credentials tied to a user
  So that API callers never need a session and cannot elevate beyond that user's ACL

  Scenario: Issuing a token persists only a hash and never leaks the secret
    Given a res-enabled runtime with a restricted user
    When I issue a scoped token for that user
    Then the returned secret is an opaque 64-character hex string
    And the stored row carries a distinct SHA-256 hash and the expiry
    And read and search_read never expose the hash or the secret

  Scenario: A bearer token authenticates JSON-RPC with the caller's uid and ACL
    Given an issued rpc-scoped token for a restricted user
    When JSON-RPC uses the bearer token with and without a forged uid
    Then the token request returns 200 with only ACL-visible fields
    And the forged-uid request is rejected with 401
    And an unknown or malformed bearer token is rejected with 401

  Scenario: Revocation and expiry fail closed
    Given an issued rpc-scoped token for a restricted user
    When the token is revoked or its expiry has passed
    Then bearer authentication returns no uid
    And JSON-RPC rejects the request with 401

  Scenario: Scope and hostile authorization headers fail closed
    Given an issued admin-scoped token and an issued rpc-scoped token
    When I authenticate with a mismatched scope, a wrong scheme or injected header text
    Then every hostile or out-of-scope attempt returns no uid
    And a matching scope returns the token's user id

  Scenario: Rotation replaces a token atomically without invalidating the identity
    Given an issued rpc-scoped token for a restricted user
    When I rotate it and then attempt a rotation with a hostile scope
    Then the old token is revoked and the new one authenticates the same user
    And the failed rotation leaves the new token valid

  Scenario: A real server accepts bearer tokens on /jsonrpc and /admin without a session
    Given a running JodooServer with authMode user, token opt-in and a superuser admin token
    When I post JSON-RPC and admin requests with the bearer token only
    Then both requests return 200 without any cookie
    And a non-superuser token cannot reach /admin
    And /jsonrpc still rejects a revoked token with 401

  Scenario: The strict configuration key keeps token authentication disabled by default
    Given the strict startup configuration schema and a res-enabled runtime
    When I resolve defaults, an explicit opt-in, an environment variable name and an unknown key
    Then tokens are disabled by default, the opt-in is validated, and the unknown key is rejected

  Scenario: A real server only accepts bearer tokens after the explicit opt-in
    Given a running JodooServer with authMode user and an issued rpc token
    When I post JSON-RPC with the bearer token before and after enabling the key
    Then the default configuration rejects it with 401 and the opt-in returns 200

  Scenario: A neutralized database rejects token-authenticated integrations
    Given an issued rpc token and a neutralized database
    When token authentication is attempted directly and through the real server
    Then both paths fail closed before resolving any uid and succeed again after neutralization is cleared

  Scenario: Token lifecycle writes last-used and audit history without leaking secrets
    Given an issued rpc token that is used, rotated and revoked
    When I authenticate twice and inspect the recorded audit rows
    Then last-used advances, every lifecycle action is recorded and no secret or hash appears in the audit

  Scenario: Bearer tokens stay isolated per database
    Given a DatabaseManager with alpha and beta databases and a token issued only in alpha
    When the same bearer token is presented to alpha and beta through database dispatch
    Then alpha accepts it, beta rejects it with 401 and neither token nor audit rows cross the boundary

  Scenario: Hostile bearer input is rate limited without locking out valid tokens
    Given an rpc token and a server with a bounded hostile-input failure window
    When the same forged bearer credential is retried past its budget
    Then authentication short-circuits for that credential, valid tokens still authenticate and limiter state stays bounded and credential-free
