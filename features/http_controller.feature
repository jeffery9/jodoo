# Odoo-compatible @http.route / http.Controller / request / Response API
# The Java API mirrors Odoo names, defaults and semantics on top of AddonRouter.

Feature: Odoo-compatible addon HTTP controller API
  As an addon author familiar with Odoo http.Controller
  I want @route, Controller, request and Response with Odoo-equivalent names and semantics
  So that HTTP endpoints compile onto the single existing router and security path

  Scenario: A @route controller returns an Odoo-style Response with headers and cookies
    Given an addon Controller with a @route method returning a Response
    When the route is dispatched through AddonRouter
    Then the response carries the requested status, headers, body and Set-Cookie values

  Scenario: request exposes env, params, httprequest, session and csrf_token
    Given an addon Controller with a @route method reading request accessors
    When the route is dispatched with path, query and body parameters
    Then request.params merges those parameters and request.httprequest exposes method and cookies
    And request current is cleared after dispatch

  Scenario: request.make_json_response and request.redirect produce valid replies
    Given an addon Controller with @route methods returning JSON and redirect responses
    When each route is dispatched
    Then the JSON reply has application/json content type and the redirect reply has a Location header

  Scenario: Declarative controller JSON accepts Odoo route keys and rejects unknown keys
    Given a controller declaration using Odoo keys csrf, website and static
    When the declaration is parsed
    Then the known keys are accepted and unknown or reserved keys fail with a bounded error

  Scenario: Invalid @route declarations fail at compilation
    Given a Controller subclass declaring an invalid route or reserved website flag
    When the routes are compiled
    Then a bounded IllegalArgumentException is raised without registering a route

  Scenario: Strict auth='user' routes require a server-derived session uid
    Given a strict RpcServer with the project addon installed
    When a user-auth route is called without a session or with a client-supplied uid
    Then the reply is 401 Problem Details and never executes as the supplied uid

  Scenario: Strict auth='public' routes never run as SUPERUSER_ID
    Given a strict RpcServer with ACL enabled and the project addon installed
    When a public route is called
    Then it executes under the non-superuser public uid and is denied by ACL when ungranted

  Scenario: CSRF protects unsafe user-authenticated controller routes
    Given a strict RpcServer with an authenticated session
    When an unsafe user-auth route is called without a valid CSRF token or with a cross-site request
    Then the reply is 403 Problem Details
    And with a valid session CSRF token and same-origin headers the route succeeds

  Scenario: Bounded request parsing and RFC 9457 errors
    Given a strict RpcServer with the project addon installed
    When an oversized body, duplicate query parameter or disallowed method is sent
    Then the reply is 413, 400 or 405 Problem Details without leaking internals

  Scenario: Deterministic route specificity and conflict rejection
    Given a strict router with overlapping addon route patterns
    When the routes are ordered
    Then more specific patterns win and duplicate pattern-method declarations fail closed

  Scenario: base.public_user is materialized with a minimal read-only ACL
    Given a strict RpcServer with res models and ACL enabled
    When a public route is called for the first time
    Then base.public_user resolves to the non-interactive reserved public uid with base.group_public
    And public ACL grants read-only access to the minimal public model set and denies writes and ungranted models

