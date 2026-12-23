Feature: Web application module and complete webclient protocol
  The web module declares an Odoo-style application and serves a pure-JDK browser
  shell driven by menu, action, view and access-control metadata. It provides
  session and action services, dataset endpoints, a tabbed shell and the full
  view family rendered by a dependency-free browser client under three-layer
  access control.

  Scenario: The web addon is packaged separately from the backend web layer
    When I inspect the web addon package and the backend web package
    Then the web addon lives under addons/web with manifest, launcher XML and static assets discovered by the addon package
    And the backend web package contains only Java HTTP and webclient protocol classes

  Scenario: The web module manifest declares an application
    When I inspect the web module manifest
    Then the module is named web and marked as an application
    And the module declares a summary, category and launcher data rows

  Scenario: Installing the web application registers its launcher data
    Given a full res-enabled runtime with a module manager
    When I install the web application
    Then the installation succeeds and generation advances
    And the web root menu and applications action are registered with xmlids

  Scenario: The web application serves an HTML shell at /web
    Given a full res-enabled runtime with a module manager
    And the web application is installed
    When I request GET /web
    Then the response is 200 with an HTML content type
    And the shell contains an opaque background, a content security policy and the app script

  Scenario: The web application serves its stylesheet and script
    Given a full res-enabled runtime with a module manager
    And the web application is installed
    When I request GET /web/app.css and GET /web/app.js
    Then both responses are 200 with their respective content types
    And the script calls /jsonrpc and /web/bootstrap

  Scenario: The web application lists installed applications
    Given a full res-enabled runtime with a module manager
    And the web application is installed
    When I request GET /web/apps
    Then the response is 200 JSON containing the web application
    And the application entry carries a name, summary, category and launcher menu id

  Scenario: The bootstrap endpoint returns menus, applications and identity
    Given a full res-enabled runtime with a module manager
    And the web application is installed
    When I request GET /web/bootstrap for uid 1
    Then the response contains uid 1, the current generation, the menu tree and the applications

  Scenario: The view endpoint returns a view descriptor and visible fields
    Given a full res-enabled runtime with a module manager
    And the web application is installed
    When I request GET /web/view for model ir.module.module and view type list
    Then the response contains a list view descriptor with arch
    And the fields map contains the name field

  Scenario: Field groups restrict the fields returned by the view endpoint
    Given a full res-enabled runtime with a module manager
    And the web application is installed
    And a model with a group-restricted field is registered
    When I request GET /web/view for that model as a user without the restricted group
    Then the restricted field is absent from the response fields

  Scenario: Unknown routes and non-GET methods are rejected
    Given a full res-enabled runtime with a module manager
    And the web application is installed
    When I request GET /web/unknown and POST /web
    Then the unknown route returns 404
    And the POST request returns 405

  Scenario: Untrusted menu names cannot inject markup into the shell
    Given a full res-enabled runtime with a module manager
    And the web application is installed
    And a menu with a script payload in its name exists
    When I request GET /web and GET /web/bootstrap
    Then the shell does not contain the raw payload
    And the bootstrap encodes the payload as a JSON string

  Scenario: The web application is served through the bounded HTTP server
    Given a full res-enabled runtime with a module manager
    And the web application is installed
    And the bounded HTTP server is started with the web application
    When I request GET /web over HTTP
    Then the response is 200 HTML
    And the completed request count increases

  Scenario: Uninstalling the web application removes its launcher data
    Given a full res-enabled runtime with a module manager
    And the web application is installed
    When I uninstall the web application
    Then generation advances and the web routes return 404
    And the web root menu and applications action rows are removed

  Scenario: The session endpoint returns identity and runtime context
    Given a full res-enabled runtime with the installed web application
    When I request GET /web/session for uid 1
    Then the session response contains uid 1, the generation and the runtime version
    And the session response contains the user and company context

  Scenario: The session endpoint accepts a caller uid override
    Given a full res-enabled runtime with the installed web application
    When I post a session request to set uid 7
    Then the session response contains uid 7

  Scenario: The action endpoint loads an act_window descriptor with views
    Given a full res-enabled runtime with the installed web application
    And a list view and an act_window action for res.partner exist
    When I request GET /web/action/load for that action
    Then the response contains the action descriptor and its views
    And the descriptor targets res.partner

  Scenario: The action endpoint marks server code actions as non-executable
    Given a full res-enabled runtime with the installed web application
    And a server action with Python code exists
    When I request GET /web/action/load for that server action
    Then the response marks the action as non-executable

  Scenario: Dataset search_read supports domain, fields, sorting and paging
    Given a full res-enabled runtime with the installed web application
    And three partner records exist
    When I request /web/dataset/search_read with a domain, order, limit and offset
    Then the returned records match the domain in the requested order and page
    And the response includes the total matching count and visible fields

  Scenario: Dataset search_read enforces record rules and field groups
    Given a full res-enabled runtime with the installed web application
    And a record rule and a group-restricted field are configured
    When I request /web/dataset/search_read as a user subject to the rule
    Then only permitted records are returned
    And the restricted field is absent from the response

  Scenario: Dataset call_kw dispatches create, search_read, write and unlink
    Given a full res-enabled runtime with the installed web application
    When I post /web/dataset/call_kw to create, read, update and delete a partner
    Then all four calls succeed and the generation is reported
    And the partner is absent after the delete

  Scenario: Dataset call_kw rejects unknown models and methods
    Given a full res-enabled runtime with the installed web application
    When I post /web/dataset/call_kw with an unknown model and an unknown method
    Then both requests return 400

  Scenario: Dataset load_views returns descriptors and field metadata
    Given a full res-enabled runtime with the installed web application
    And a list view and an act_window action for res.partner exist
    When I request /web/dataset/load_views for list, form and search
    Then the response contains descriptors for all requested view types
    And the fields metadata includes the name field

  Scenario: Dataset read_group returns aggregated groups
    Given a full res-enabled runtime with the installed web application
    And a list view and an act_window action for res.partner exist
    When I request /web/dataset/read_group grouped by company_id
    Then the response returns grouped rows with a count aggregate

  Scenario: The webclient shell provides a tabbed workspace and notifications
    Given a full res-enabled runtime with the installed web application
    When I request GET /web
    Then the shell contains a tab bar, a notification region and a view switcher
    And the shell declares a content security policy with no external sources

  Scenario: The webclient script implements the full view family
    Given a full res-enabled runtime with the installed web application
    When I request GET /web/app.js
    Then the script implements list, form, search, kanban, graph, pivot and calendar views
    And the script talks to /web/session, /web/action/load and /web/dataset/call_kw
    And the script escapes HTML before inserting dynamic content

  Scenario: The webclient loads a layered semantic SDK before the application
    Given a full res-enabled runtime with the installed web application
    When I request GET /web and each declared SDK module
    Then the shell loads the semantic SDK modules before the application script
    And the SDK exposes event bus, expression, domain, modifier, arch IR, RPC, session, record, action manager and registries
    And the application consumes the compiled view IR and preserves the jodoo and jodooComponents contracts
    And every SDK module stays self-contained without external URLs or dynamic code evaluation

  Scenario: The webclient supports Odoo-style module definition and patching
    Given a full res-enabled runtime with the installed web application
    When I request GET /web and the module loader script
    Then the shell loads the module loader after the registries and before the application script
    And the loader exposes odoo.define, odoo.require, odoo.patch and odoo.unpatch
    And the application defines core web modules and exposes patchable registries
    And patching delegates through _super without dynamic code evaluation

  Scenario: Webclient asset bundle stays self-contained
    Given a full res-enabled runtime with the installed web application
    When I request GET /web/app.css and GET /web/app.js
    Then neither asset references an external URL or third-party library

  Scenario: Webclient dataset endpoints reject malformed requests
    Given a full res-enabled runtime with the installed web application
    When I request /web/dataset/search_read without a model
    And I post an empty body to /web/dataset/call_kw
    Then both requests return 400
