Feature: External addon packages, Java models, controllers and view integration
  An addon package is a self-contained Odoo-style module installed through
  ModuleManager. It defines its models, fields, ordered method layers and HTTP
  controller routes in compiled Java, ships XML views, actions, menus and
  browser assets from its own directory, overrides standard CRUD methods, and
  exposes object methods through view buttons. Everything is published and
  withdrawn atomically in one Registry generation with generation pinning and
  three-layer access control; no runtime compilation or class generation occurs.

  Scenario: The addons directory exposes the project package manifest
    When I discover addon packages on the classpath
    Then the project package is present with a valid application manifest
    And the manifest declares web as a dependency and a kanban renderer asset

  Scenario: Installing the project addon publishes its models and launcher data
    Given a full res-enabled runtime with web installed
    When I install the project addon
    Then project.task and project.project are present in the registry
    And the task views, actions and menus are registered with xmlids
    And generation advances atomically

  Scenario: Compiled addon code stays unresolved until the module is enabled
    Given a full res-enabled runtime with web installed
    When I register the discovered addon packages
    Then the project manifest carries code class names but no loaded hooks
    And project.task and the project controller routes are absent
    When I enable the project addon
    Then project.task and the project controller routes are published
    When I disable the project addon
    Then project.task and the project controller routes are withdrawn

  Scenario: XML initialization data resolves xmlid references and field types
    Given the project addon is installed
    When I inspect the project menus
    Then each child menu points to the project root menu by id
    And each menu action points to its declared action with the correct model

  Scenario: The bootstrap endpoint advertises addon browser assets
    Given the project addon is installed
    When I request GET /web/bootstrap
    Then the response lists the project stylesheet and script in install order
    And each asset path is served under /web/addons/project/static/src/

  Scenario: The web app serves addon static assets from the package directory
    Given the project addon is installed
    When I request the project stylesheet and script
    Then both responses are 200 with their respective content types
    And the script registers the project_board js_class kanban view description
    And traversal outside the package static directory is rejected

  Scenario: The board action opens the ir.ui.view kanban view through the webclient view stack
    Given the project addon is installed
    When I request /web/action/load for the project board action
    Then the descriptor is an act_window on project.task with kanban first in view_mode
    And the descriptor carries the act_window action type
    And the kanban arch selects the project_board js_class renderer and groups by the server state field
    And the kanban arch declares the star and state transition object buttons

  Scenario: Project tasks can be created, read, updated and deleted through dataset endpoints
    Given the project addon is installed
    When I post create, search_read, write and unlink calls for project.task
    Then all four calls succeed with visible project.task fields
    And the task is absent after the delete

  Scenario: The browser client dispatches client actions and the addon only decorates the arch-driven kanban view
    Given the web client shell and the project kanban renderer
    When I inspect the shell and the addon view description
    Then the shell loads addon assets from bootstrap before rendering
    And the client exposes a component registry and dispatches ir.actions.client by tag
    And the addon extends the generic kanban view through a js_class description and only decorates cards
    And the addon hardcodes no column, priority or state list and writes no page markup
    And the generic kanban view derives its columns and labels from the arch grouping field and server selection metadata

  Scenario: Uninstalling the project addon withdraws its models, data and assets
    Given the project addon is installed
    When I uninstall the project addon
    Then project.task and project.project are removed from the registry
    And the project xmlids are removed
    And its static assets return 404

  Scenario: Java code declares models, fields and method layers without JSON model files
    Given a runtime with the project addon installed
    When I inspect the Java model declarations and the project.task and project.project definitions
    Then both models and their typed fields are contributed by the project addon Java code
    And every project.task and project.project method layer is implemented in Java
    And no JSON model or controller declaration file is required by the project addon

  Scenario: Java controller handlers serve every project endpoint
    Given a runtime with the project addon installed
    When I request the project board endpoints and task action endpoints
    Then every route is backed by a Java handler with matching auth and response type
    And the handlers invoke the Java model methods through Env

  Scenario: Java-defined models and routes follow the module lifecycle and access control
    Given a runtime with the project addon installed and ACL enabled
    When I uninstall the project addon and inspect the registry and router
    Then the Java-defined models, method layers and controller routes are withdrawn atomically

  Scenario: Addon model methods are installed into the registry method chain
    Given a runtime with the project addon installed
    When I inspect project.task and project.project method declarations
    Then the state, star, priority and summary methods are present
    And calling them through Env.invoke updates task records

  Scenario: Java methods handle per-record flags, parameters and cross-model writes
    Given a runtime with the project addon installed
    When I apply action_toggle_star to two tasks and action_set_priority with a parameter
    Then each task star is evaluated against its own record
    And the priority parameter is written to the task
    And project action_archive_tasks archives the project tasks by domain

  Scenario: Addon controller routes are implemented in Java in the addon package
    Given a runtime with the project addon installed
    When I inspect the project controller declarations
    Then the routes cover json and http response types and none, public and user auth
    And path parameters such as int id are parsed into integer values

  Scenario: Controller endpoints respond according to auth and type
    Given a runtime with the project addon installed
    When I request /project/ping, /project/board/banner and /project/board/summary
    Then the none-auth json route returns the project status
    And the none-auth http route returns plain text
    And the public route invokes the project.task board_summary model method

  Scenario: Controller path parameters and body templates invoke model methods
    Given a runtime with the project addon installed
    When I post start, done, star and priority requests for a task
    Then the task state, star flag and priority are updated by the addon methods
    And each response carries the current generation and route

  Scenario: Controller routes enforce authentication, HTTP methods and installed state
    Given a runtime with the project addon installed
    When I call a user-auth route without uid, with a disallowed method or an unknown path
    Then authentication, method and not-found errors are returned
    And uninstalling the project addon withdraws every controller route

  Scenario: Addon model methods respect access control
    Given a runtime with the project addon installed and ACL enabled
    When a user without write rights on project.task calls a controller route
    Then the request is refused with access denied
    And granting write rights allows the same model method to succeed

  Scenario: The browser client exposes controller calls and arch object buttons to addon views
    Given the web client shell and the arch-driven kanban view
    When I inspect the shell and the view stack
    Then the client exposes a controller helper with caller uid
    And kanban cards render the arch object buttons and dispatch them through the dataset

  Scenario: Addon Java code classes are loaded and contribute named method layers
    Given a runtime with the project addon installed
    When I inspect the addon code declaration and the project.task method chain
    Then the project addon Java implementation is loaded from the classpath
    And the Java method layers are attributed to the project module

  Scenario: A Java method guards a state transition while completing active tasks
    Given a runtime with the project addon installed
    When I call action_done on a cancelled task and on an active task
    Then the Java method rejects the cancelled task
    And the active task is completed by the Java write

  Scenario: A Java-only model method computes business dates and validates parameters
    Given a runtime with the project addon installed
    When I call action_postpone with valid and invalid day counts
    Then the due date is advanced by the requested number of days
    And out-of-range or missing day counts are rejected

  Scenario: A Java-only model method computes a domain and writes matching records
    Given a runtime with the project addon installed and overdue tasks of mixed priority
    When I call action_escalate_overdue
    Then only active overdue non-high tasks are raised to high priority
    And the number of updated tasks is returned

  Scenario: Java-defined controller routes are registered and withdrawn with the addon
    Given a runtime with the project addon installed
    When I inspect the code-defined controller routes
    Then the none-auth info route, user-auth postpone route and escalate route are present
    And uninstalling the project addon withdraws every code-defined route

  Scenario: Java controller handlers bind path, body, query and uid and invoke model methods
    Given a runtime with the project addon installed
    When I post to the code-defined postpone and escalate routes
    Then the path id, request body days and caller uid reach the Java handler
    And the query days fallback, authentication and method guards are enforced

  Scenario: Java business logic enforces model access control
    Given a runtime with the project addon installed and ACL enabled
    When a user without write rights on project.task calls a code-defined method and controller
    Then the Java method and the Java controller are refused with access denied
    And granting write rights allows both to succeed

  Scenario: Addon CRUD method layers join the project.task chain and delegate with super
    Given a runtime with the project addon installed
    When I inspect the project.task method chain for create, write, unlink and search_read
    Then each CRUD method has a Java layer attributed to the project module
    And calling the CRUD methods delegates through the base ORM layer

  Scenario: An addon create override normalizes values before delegating to super
    Given a runtime with the project addon installed
    When I create a project.task through the web dataset call_kw endpoint with padded and blank names
    Then the stored name is trimmed and the blank name is rejected
    And the new record id is returned

  Scenario: An addon write override normalizes names and rejects blank updates
    Given a runtime with the project addon installed and a task record
    When I write a padded name and then a blank name through /web/dataset/call_kw
    Then the padded name is stored trimmed and the blank name is rejected
    And the original name remains unchanged after the failed write

  Scenario: An addon unlink override protects starred tasks
    Given a runtime with the project addon installed and a plain task and a starred task
    When I unlink both tasks through /web/dataset/call_kw
    Then the request is rejected and both tasks still exist
    And unlinking only the plain task succeeds

  Scenario: An addon search_read override applies a default order only when the caller omits one
    Given a runtime with the project addon installed and tasks with different sequence values
    When I read tasks through /web/dataset/search_read without and with an explicit sort
    Then the default order follows sequence and id
    And an explicit sort overrides the addon default

  Scenario: CRUD overrides also apply to JSON-RPC dispatch
    Given a runtime with the project addon installed
    When I call create, write and search_read through /jsonrpc
    Then the addon normalization is applied on every path

  Scenario: View object buttons expose declared methods through load_views and call_kw
    Given a runtime with the project addon installed
    When I load the project.task form, list and kanban views and call a button method
    Then every view arch declares object buttons bound to project.task methods
    And calling action_mark_high through /web/dataset/call_kw sets the priority to high

  Scenario: CRUD overrides and view buttons enforce access control and follow the addon lifecycle
    Given a runtime with the project addon installed and ACL enabled
    When a restricted user calls an overridden write method and I uninstall the project addon
    Then the restricted write is refused with access denied
    And after uninstall the CRUD layers and view buttons are withdrawn and base ORM dispatch is restored

  Scenario: The project addon follows the Odoo addon physical layout
    Given a runtime with the project addon installed
    When I inspect the project addon directory structure
    Then the manifest, README, description, icon, models, controllers, views, data, security, i18n and static description are present
    And every Java model and controller implementation is compiled from its standard directory

  Scenario: Views and demo data are organized in Odoo standard XML directories
    Given a runtime with the project addon installed
    When I inspect the project XML data sources
    Then views, actions and menus are loaded from views/project_views.xml
    And demo records are kept separately in data/project_demo.xml without affecting installed data

  Scenario: Security, translation, icon and description resources are parsed from standard locations
    Given a runtime with the project addon installed
    When I inspect the security CSV, translation template, icon and description page
    Then the model access rows declare Odoo standard columns and boolean permissions
    And the i18n template is discovered and the icon and description page are served from the addon package

  Scenario: Webclient and addon stylesheets follow the Odoo community blue-purple palette
    Given a runtime with the project addon installed
    When I request the webclient stylesheet and the project stylesheet
    Then both stylesheets use the community blue-purple brand token #71639e and no enterprise colours
