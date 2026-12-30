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
