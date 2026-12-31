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

  Scenario: The web application lists top-level menus as applications
    Given a full res-enabled runtime with a module manager
    And the web application is installed
    When I request GET /web/apps
    Then the response is 200 JSON containing the web root menu as an application
    And the application entry carries the menu id and xmlid

  Scenario: The app switcher lists exactly the visible top-level menus
    Given installed addons with root menus
    When I request GET /web/bootstrap for uid 1
    Then each root menu appears once as an app in menu order with its own id and xmlid
    And a root menu is an app even when its addon is not marked application
    And module catalog names are not app names

  Scenario: Home hides the navbar and menus but keeps the systray
    Given the app switcher showing top-level menus
    When Home opens
    Then the navbar brand, breadcrumbs and menu sections are hidden
    And the systray stays visible on the Home screen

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

  Scenario: The session endpoint rejects a caller uid override
    Given a full res-enabled runtime with the installed web application
    When I post a session request to set uid 7
    Then the request is rejected and the logged-in uid cannot be changed

  Scenario: The action endpoint loads an act_window descriptor with views
    Given a full res-enabled runtime with the installed web application
    And a list view and an act_window action for res.partner exist
    When I request GET /web/action/load for that action
    Then the response contains the action descriptor and its views
    And the descriptor targets res.partner

  Scenario: The action endpoint returns the server code action descriptor
    Given a full res-enabled runtime with the installed web application
    And a server action with a compiled handler exists
    When I request GET /web/action/load for that server action
    Then the response carries the server action descriptor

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
    And the script loads the session through the SDK, uses the ORM service and escapes HTML before inserting dynamic content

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

  Scenario: The shell loads the semantic search manager before the module loader
    Given a full res-enabled runtime with the installed web application
    When I request GET /web and GET /web/sdk/search.js
    Then the shell loads search.js after registry.js and before loader.js and app.js
    And the module exposes SearchManager without external URLs or dynamic code evaluation

  Scenario: Dataset endpoints accept JSON array parameters from the browser SDK
    Given a full res-enabled runtime with the installed web application
    And a list view and an act_window action for res.partner exist
    When I request dataset endpoints with JSON array views, fields and aggregates
    Then the views, fields and aggregates are parsed correctly

  Scenario: Dataset endpoints report the active registry generation
    Given a full res-enabled runtime with the installed web application
    And a list view and an act_window action for res.partner exist
    When I request /web/dataset/search_read, /web/dataset/load_views and /web/dataset/read_group
    Then each response carries the current generation

  Scenario: The webclient renders search filters, grouped form layout and relational display names
    Given a full res-enabled runtime with the installed web application
    When I request GET /web/app.js and the semantic SDK modules
    Then the client evaluates search view filter domains and separator groups
    And the client renders form groups from compiled arch with reactive modifiers
    And relational values are resolved through web_read display_name with a display-name cache

  Scenario: The webclient persists view state in URL hash and guards asynchronous renders
    Given a full res-enabled runtime with the installed web application
    When I request GET /web/app.js
    Then the client serializes filters, groupby, sort, paging and aggregate into the URL hash
    And stale render responses are discarded with a render token and registry generation is monitored

  Scenario: The webclient supports grouped lists, numeric aggregates and month-based calendar
    Given a full res-enabled runtime with the installed web application
    When I request GET /web/app.js
    Then the list view renders grouped rows with expandable details
    And graph and pivot views honor the selected aggregate and second grouping level
    And the calendar renders the displayed month instead of a fixed date

  Scenario: An executable JavaScript test suite covers the semantic SDK
    Given the webclient source tree and the unified verification script
    When I inspect the JavaScript test entry point and suite
    Then the verification script runs the JavaScript suite after the Java suite
    And the suite covers domain, modifier, arch layout, search manager, display names, action manager, module loader and application contracts

  Scenario: The server evaluates onchange through the model method chain and computed fields
    Given a full res-enabled runtime with the installed web application
    When I call /web/dataset/onchange for a changed form field
    Then the response returns computed values and an optional warning
    And restricted fields are excluded from the onchange result

  Scenario: The client applies onchange results to form fields without recursion
    Given the webclient source tree and the unified verification script
    When I run the executable JavaScript SDK and runtime suites
    Then the onchange manager calls the model onchange method, applies field diffs silently and surfaces warnings
    And form field edits trigger onchange and update dependent controls

  Scenario: The runtime layer owns components, registries, field widgets and view construction
    Given a full res-enabled runtime with the installed web application
    When I request the shell and runtime modules from GET /web
    Then the shell loads sdk modules before runtime modules and app.js last
    And the runtime provides a component base, ordered registries, field widgets and a view builder
    And the runtime registers search, list, form, kanban, graph, pivot, calendar and dashboard views
    And unknown runtime module paths are rejected while declared modules are served

  Scenario: The runtime parses hierarchical menus and gates progressive shell surfaces
    Given a full res-enabled runtime with the installed web application
    When I request the shell and runtime modules from GET /web
    Then the shell loads shell.js, menu.js and bridge.js before index.js and app.js
    And the runtime parses flat menu maps into apps, subsections and actionable items
    And the runtime tracks core shell surfaces with a progressive takeover gate and outlet fallback

  Scenario: The addon bridge installs with queued registration flush and action handler dispatch
    Given a full res-enabled runtime with the installed web application
    When I request GET /web/runtime/bridge.js and run the executable runtime suite
    Then the bridge exposes window.jodooBridge with field, view, renderer, action and formatter registration
    And queued addon registrations flush on bridge installation without blocking startup
    And the bridge delegates bus events, action handlers and doActionButton calls

  Scenario: The shell debounces search and exposes CSV export and notification history
    Given the webclient source tree and the unified verification script
    When I run the executable browser application harness
    Then the shell debounces search input before refreshing the active view
    And the list view exports a UTF-8 CSV through the download event with the model filename
    And the notification center lists recent messages in a drawer

  Scenario: The browser application executes from the real shell markup without runtime errors
    Given the webclient source tree and the unified verification script
    When I run the executable browser application harness
    Then the application boots from index.html and renders applications and menus
    And menu navigation loads views and list records, and form edits save through dataset call_kw
    And SSR hydration reuses server-rendered DOM without bootstrap RPC

  Scenario: The shell provides a dependency-injection service container and progressive surfaces
    Given a full res-enabled runtime with the installed web application
    When I request GET /web and the shell SDK module
    Then the shell loads shell.js after search.js and before loader.js and app.js
    And the SDK provides a service container, progressive shell surfaces and a command palette
    And the application registers core services and surfaces without external libraries

  Scenario: The modern web app provides theme switching, command palette, drawer and accessible states
    Given a full res-enabled runtime with the installed web application
    When I request GET /web, GET /web/app.css and GET /web/app.js
    Then the shell declares accessible regions for command palette and drawer
    And the stylesheet supports light and dark themes, responsive layout, skeleton loading and empty states
    And the application toggles the theme, opens the command palette and renders accessible loading and empty states

  Scenario: The webclient loads a validated WebAssembly domain kernel with JavaScript fallback
    Given a full res-enabled runtime with the installed web application
    When I request GET /web and GET /web/wasm/domain.wasm
    Then the shell loads wasm.js after domain.js and before app.js
    And the binary is a deterministic WebAssembly MVP kernel generated at build time
    And the SDK evaluates numeric prefix domains through the kernel and falls back to JavaScript
    And non-i32 values and kernel traps always fall back to JavaScript

  Scenario: The server renders the first screen with an embedded hydration payload
    Given a full res-enabled runtime with the installed web application
    And a list view and an act_window action for res.partner exist
    When I request GET /web with a model deep link
    Then the response contains server-rendered menus, apps and record rows
    And the response embeds a JSON hydration payload without inline JavaScript
    And restricted fields are excluded from the rendered rows and the hydration payload

  Scenario: The SSR skeleton hands off to islands through the qweb controller
    Given the SSR skeleton and the qweb template controller
    When the client reads the initial state
    Then it pulls merged templates and mounts islands into placeholders instead of hydrating DOM
    And island state tracks the reactive registry generation and re-renders on change

  Scenario: Server rendering excludes restricted fields for unprivileged callers
    Given a full res-enabled runtime with the installed web application
    When I request GET /web with a model deep link as a restricted user
    Then readable records appear in the rendered first screen
    And restricted fields are omitted from the rendered rows and the hydration payload

  Scenario: The server compiles view arch into semantic JSON IR ahead of the client
    Given a full res-enabled runtime with the installed web application
    And a list view and an act_window action for res.partner exist
    When I request /web/dataset/load_views and /web/view for res.partner
    Then each view descriptor carries a server-compiled semantic IR tree
    And the IR preserves field names, attributes, modifiers and child order
    And the SDK consumes server IR without parsing XML when the IR is present

  Scenario: The shell mounts progressive surface outlets on real DOM regions
    Given a full res-enabled runtime with the installed web application
    When I request GET /web and the runtime shell module
    Then the shell marks navbar, app switcher, control panel, workspace, dialogs and drawers as surface outlets
    And the runtime declares core shell surfaces, view and client action resolution, and handoff loop guards
    And the application gates boot on core surface availability and renders fallback notices for unimplemented views

  Scenario: The web shell emits progressive shell and HTTP security headers
    Given a full res-enabled runtime with the installed web application
    When I request GET /web and a runtime module
    Then the shell response carries the X-WebClient-Shell header and a strict HTTP content security policy
    And static assets carry nosniff and no-cache headers while protocol responses carry no-store

  Scenario: The shell absorbs typed notifications and session metadata from apps web client
    Given the webclient source tree and the executable runtime tests
    When I run the shell notification and session contracts
    Then the notification center tracks unread entries and supports mark all as read and clear all
    And session metadata exposes company, currencies, user context and home action id

  Scenario: The browser shell is composed from layered stores, child components and one async gate
    Given the webclient source tree and the executable runtime tests
    When I run the composition and shell chrome contracts
    Then the runtime provides composable stores, a per-view store and one scoped async generation gate
    And shell chrome regions are child components with declarative delegates and region-wise updates
    And view records stay isolated per view while onchange and view loads share the generation gate

  Scenario: The browser shell normalizes Odoo load_menus envelopes for navigation
    Given a full res-enabled runtime with the installed web application
    When I request GET /web and /web/bootstrap with menus from MenuService.loadMenus
    Then each application launcher references its own root menu xmlid
    And server-rendered navigation includes the app and submenu buttons
    And the browser shell parses the normalized flat menu map into navigable menus

  Scenario: View descriptors expose selection and relation metadata for editable browser forms
    Given a full res-enabled runtime with the installed web and project addons
    When I request /web/dataset/load_views for the project task form
    Then selection fields carry their allowed values and defaults
    And browser widgets render flat or paired selection options without truncating codes
    And new record forms preselect valid option defaults
    And relation fields carry their comodel for browser widgets

  Scenario: Selection metadata exposes Odoo-style human-readable labels to browser widgets
    Given an installed project addon
    When I request /web/dataset/load_views and /jsonrpc fields_get for project.task
    Then selection fields carry [value, label] pairs with Odoo CE display labels
    And field labels survive meta-model and declarative codec round-trips

  Scenario: The browser shell presents Odoo-consistent navigation, control panel and view chrome
    Given the webclient source tree and the executable browser application harness
    When I request GET /web and the stylesheet and boot the real shell
    Then the shell uses Odoo Community Edition's blue-purple brand palette without Enterprise colours, navbar, app drawer and menu sections
    And the control panel exposes search facets, filters, group-by menus and view switches
    And list, form and kanban views render Odoo-style sheets, statusbars and hover actions

  Scenario: The browser shell composes an action container, control panel and cog menu
    Given the webclient source tree and the executable browser application harness
    When I boot a model action in the real shell
    Then the action container owns the active action, view switching and view lifecycle
    And the control panel composes breadcrumb, pager, search facets and cog slots
    And the cog menu exposes built-in and registered action items for the active selection

  Scenario: Advanced shell components degrade safely on empty selection and unknown action items
    Given the webclient source tree and the executable browser application harness
    When I invoke the cog menu with no selection and an unregistered item or close the action container
    Then selection-dependent items stay hidden and unknown items report a warning without crashing
    And closing the action container clears the active view and resets the control panel

  Scenario: Computed fields expose dependencies, stay read-only and react to form edits
    Given a full res-enabled runtime with the installed web application
    When I request field metadata for a computed field and evaluate onchange after editing its dependency
    Then the metadata carries compute, store and depends flags
    And onchange recomputes the dependent field from dotted paths
    And browser form widgets keep computed fields read-only while editing dependencies triggers onchange

  Scenario: The webclient exposes a My Profile menu for the current user
    Given a full res-enabled runtime with the installed web application
    When I request GET /web, /web/profile and the installed web menu tree
    Then the navbar user menu exposes a My Profile action
    And the installed actions register My Profile bound to the res.users form
    And GET /web/profile returns only the current user's editable profile fields
    And POST /web/profile updates only the current user's allowed profile fields

  Scenario: Backend computed values are returned to the webclient for display
    Given a full res-enabled runtime with the installed web application
    When I read stored and non-stored computed fields through web dataset endpoints
    Then search_read and call_kw read return the backend-computed values
    And writing a dependency refreshes the computed values returned to the frontend
    And browser forms re-read backend-computed values after saving

  Scenario: View switching excludes the search view
    Given a full res-enabled runtime with the installed web application
    When the browser switches between loaded views of a model
    Then the view switcher offers only switchable main view types without search
    And attempting to switch to the search view is rejected
    And the search view still configures the control panel filters and group-bys

  Scenario: Opening an action honours the first requested view_mode
    Given a full res-enabled runtime with the installed web application
    When the browser opens an action whose view_mode starts with kanban and also offers list and form
    Then the kanban view is the initial view rather than the list
    And a list-first action still opens the list
    And a deep link to that action honours its view_mode instead of a hardcoded view order
    And an explicit hash view or a requested record still wins over the view_mode order

  Scenario: The webclient fully implements the OWS view system and view data contracts
    Given a full res-enabled runtime with the installed web application
    When I request the session, view descriptors and view runtime modules
    Then the runtime preserves the View, descriptor, Controller and WithSearch identity stack
    And View setup validates resModel, type, arch/fields and searchViewArch/searchViewFields pairings
    And willStart loads the view and prop changes reload only on arch, type or resModel
    And descriptor props hooks and Controller components drive the fixed WithSearch layer
    And view_info and load_views expose the normative view and field metadata contracts

  Scenario: The webclient fully implements the OWS action system and action data contracts
    Given a full res-enabled runtime with the installed web application
    When I request the action endpoints and action runtime modules
    Then the action runtime adopts only the last concurrent doAction request
    And unknown action types throw while all six built-in types dispatch to their executors
    And act_window navigation checks uncommitted changes before proceeding
    And client actions resolve by tag through the actions registry and extensions through actionHandlersRegistry
    And action load, run and breadcrumbs endpoints follow the normative action data contracts

  Scenario: The webclient preserves the OWS NavBar and systray identity surface
    Given a full res-enabled runtime with the installed web application
    When I request the navbar runtime module and shell registry categories
    Then the navbar renders the web.NavBar, web.MenuDropdown and web.UserMenu identities
    And the systray registry admits entries by isDisplayed in reversed sequence order
    And the user menu consumes user_menuitems factories with show and sequence
    And registry categories emit UPDATE events so navbar extensions mount live

  Scenario: The webclient follows Odoo navbar menu, control panel, cog and search favorite semantics
    Given a full res-enabled runtime with the installed web application
    When I open the webclient shell and a model action
    Then application menus render directly in the navbar with dropdown subsections
    And the app switcher opens only the application drawer without popping up menus
    And the control panel left shows Create and Edit in read mode and Save and Discard in edit mode
    And the cog separates Print PDF from duplicate, export, unlink, archive, unarchive and context-bound actions
    And the cog executes record actions and bound actions over the multi-record active_ids selection
    And the search view saves, applies and removes favorites persisted per user and model

  Scenario: The webclient applies the select-then-act UX principle to record actions
    Given a full res-enabled runtime with the installed web application
    When I open a model action and change the row selection
    Then control panel Create stays available without a selection
    And list toolbar object buttons, Delete Selected and Export CSV stay disabled until rows are selected
    And the cog hides Print PDF, Export, bound reports and registered actions until rows are selected
    And selecting a row emits selection-change and enables Edit, the toolbar and the cog record actions
    And selecting multiple rows runs record methods, CSV export and bound actions over active_ids
    And model-bound context actions and Create remain available as explicit exceptions

  Scenario: The webclient aligns its shell chrome and list layout with Odoo UX
    Given a full res-enabled runtime with the installed web application
    When I open a model action and inspect the control panel and content sheet
    Then the navbar breadcrumb shows the active application while the control panel shows the action title
    And the view switcher renders icon buttons inside the control panel bottom row
    And application menus open their dropdown on click as well as hover
    And the list view has no duplicate toolbar or pager and highlights selected rows
    And the search bar relies on live search without a redundant Search button

  Scenario: The base addon exposes meta models under their own root menu
    Given the base addon installed beside the web application
    When I load menus, window actions and views for the meta model family
    Then the navbar shows a Meta Models root menu with Models, Fields, Constraints and External Identifiers
    And each submenu loads an act_window for its ir.model* model with list and form views
    And web dataset create, write and unlink on meta models evolve registry declarations atomically

  Scenario: The webclient opens standard forms as Odoo inline form sheets with Community Edition colors
    Given the webclient source tree and the executable browser application harness
    When I open a record or create a new record in a model action
    Then the form renders in the workspace as an o_form_sheet with statusbar actions instead of a modal dialog
    And the control panel shows the record breadcrumb, Edit in read mode and Save and Discard in edit mode while hiding the pager
    And discarding or saving returns to the underlying list view
    And target=new dialogs such as My Profile still open in the modal dialog
    And the stylesheet uses Odoo Community Edition brand blue-purple without Enterprise accents

  Scenario: The web shell protects success, static and error responses with security headers
    Given a full res-enabled runtime with the installed web application
    When I request the shell, static assets, API routes and rejected responses
    Then the shell carries a strict content security policy, nosniff and no-store headers
    And static assets carry nosniff and no-cache headers while API responses carry nosniff and no-store
    And 400, 403, 404 and 405 responses also carry nosniff and no-store headers

  Scenario: Static asset routes enforce a strict whitelist and reject path traversal
    Given a full res-enabled runtime with the installed web application
    When I request whitelisted SDK and runtime modules beside traversal and unknown addon paths
    Then whitelisted modules are served with nosniff while escaped or parent-directory paths return 404
    And unknown module names and uninstalled addon assets return 404 without exposing package files

  Scenario: Server-side rendering escapes hostile strings and keeps hydration JSON inert
    Given a full res-enabled runtime with the installed web application
    When I render the shell for menus, records and errors containing HTML and script closing payloads
    Then dynamic markup and attribute values are HTML-escaped in the first-screen DOM
    And the hydration payload escapes angle brackets, ampersands and Unicode line separators
    And no inline script or external asset can be injected through untrusted names

  Scenario: Web endpoints enforce ACL, field groups and record rules consistently
    Given a restricted user with model ACL, field groups and a record rule on a document model
    When I request views, datasets, onchange and server actions through the web endpoints
    Then denied model and field access returns 403 or hides restricted fields on every endpoint
    And record rules filter search_read, read_group and load_views results for the caller

  Scenario: My Profile requires an explicit matching uid and rejects privileged fields
    Given a full res-enabled runtime with the installed web application
    When I post profile updates with missing, mismatched or privileged uid and field values
    Then missing or mismatched uid is rejected with 400 without modifying any user
    And privileged fields such as login, password and group_ids are rejected
    And an explicit matching uid updates only the allowed profile fields

  Scenario: Form chatter capability is advertised for mail.thread models and message_post creates chatter messages
    Given a web runtime with the installed mail addon and a mail.thread document model
    When I request search_read and load_views for mail.thread and plain models
    Then only mail.thread models advertise chatter support
    And posting a message through /web/dataset/call_kw creates a mail.message linked to the record

  Scenario: Web dataset endpoints forward Odoo context and onchange returns ACL-filtered domains
    Given a web runtime with search_read, call_kw and onchange endpoints
    When I pass context active_test and default_name to dataset requests and trigger a domain onchange
    Then archived records appear only when active_test is false, create applies default_name, and onchange domain keys respect field groups

  Scenario: Webclient UX semantics match the Odoo community action selection and archived model conventions
    Given the webclient source tree and the executable browser application harness
    When I inspect archived filters, breadcrumb navigation, list selection, cog actions and inline form buttons
    Then models with an active field expose an Archived filter that sets active_test to false
    And breadcrumb parents navigate back to the action while inline form Save and Discard live only in the control panel
    And select-all uses indeterminate state, Archive and Unarchive are mutually exclusive, and browser tests lock these semantics

  Scenario: Form views edit one2many and many2many fields as inline Odoo relation lists
    Given the webclient source tree and the executable browser application harness
    When I render a form with x2many fields and arch widget attributes, add a related line and remove another
    Then x2many widgets render labelled relation rows, add-line and remove controls, and many2many_tags chips
    And saving the form writes integer id lists rather than string values

  Scenario: Existing inline forms open in Odoo readonly mode and switch to edit mode from the control panel
    Given the webclient source tree and the executable browser application harness
    When I open an existing record from a list and choose Edit in the control panel
    Then the form renders o_form_readonly with disabled controls until Edit is chosen
    And the control panel exposes Edit in read mode and Save and Discard in edit mode

  Scenario: The shell and navigation match Odoo community navbar, active menu and app drawer semantics
    Given the webclient source tree and the executable browser application harness
    When I render the navbar, hierarchical menus and the application drawer
    Then the navbar shows the active application as o_menu_brand beside the nine-dot app switcher
    And menu sections mark the active item with aria-current and render nested submenus that keep ancestor sections open and close on Escape
    And open menus delay closing when focus or the pointer leaves the navbar so focus can move between entries
    And the app drawer provides a search filter over applications

  Scenario: Form widgets and SVG views use the Odoo community blue-purple design language
    Given the webclient source tree and the executable browser application harness
    When I inspect form widgets, chart and map SVG markup and the stylesheet
    Then boolean_toggle, priority and color widgets expose Odoo field markup and persist typed values
    And graph and map views use theme CSS variables instead of hardcoded non-Odoo colours

  Scenario: Generated webclient markup obeys the strict CSP without inline styles
    Given the webclient source tree and the executable browser application harness
    When I render menu sections and colour palette widgets under the strict style-src CSP
    Then generated markup contains no inline style attributes
    And menu indentation and palette backgrounds come from stylesheet attributes

  Scenario: One-to-many lines expose Odoo reorder handles and the pager offers first and last pages
    Given the webclient source tree and the executable browser application harness
    When I reorder an inline one2many row and navigate to the last page of a list
    Then the x2many line shows accessible move controls and persists the reordered id list
    And the control panel pager exposes first, previous, next and last page buttons

  Scenario: Typed Odoo form widgets render monetary, percentage, contact, url and image fields safely
    Given the webclient source tree and the executable browser application harness
    When I render typed form fields with currency, percentage, contact, url and image widgets
    Then fields show Odoo prefixes, suffixes and semantic input types using defined theme tokens
    And unsafe url protocols and image sources are never rendered as active links or images

  Scenario: Kanban groups and cards follow Odoo community layout with counters, colour strips and priorities
    Given the webclient source tree and the executable browser application harness
    When I render a grouped kanban view over records with colour and priority fields
    Then each group header shows a record counter and each card carries an Odoo colour strip and priority stars

  Scenario: Kanban columns come from server selection metadata and an addon js_class renderer only decorates cards
    Given the webclient source tree and the executable browser application harness
    When I render a kanban view whose arch declares default_group_by over a selection field
    Then every declared selection value is a column with its server label, including empty columns with a zero counter
    And the arch grouping field wins over the first selection field
    When I load the project addon asset and resolve the kanban arch js_class
    Then the addon registers a js_class view description without replacing the generic kanban description
    And the addon renderer inherits the selection-driven columns and decorates cards with server field labels
    And the addon asset hardcodes no column, priority or state list and writes no page markup

  Scenario: ir.actions.report exposes report metadata and binding_type=report to the cog
    Given an ir.actions.report bound to res.partner
    When I load the action and cog bindings
    Then report metadata and binding_type=report are exposed

  Scenario: QWeb reports render PDF, HTML and text from real records
    Given a QWeb ir.actions.report and real records
    When I render PDF, HTML and text
    Then the documents contain record values and proper headers

  Scenario: Reports persist attachments when attachment_use is set and escape hostile text
    Given attachment_use and hostile record text
    When I render a report
    Then the attachment is persisted and HTML is escaped

  Scenario: The bounded HTTP server serves raw /report documents
    Given the bounded HTTP server and a QWeb report
    When I request /report/html over HTTP
    Then the raw document is served

  Scenario: The project addon ships bound QWeb PDF and HTML report actions
    Given the project addon report data
    When I inspect its manifest and QWeb template
    Then PDF and HTML reports are bound to project.task

  Scenario: Report actions generate a document URL and invoke the host report handler
    Given an ir.actions.report action in the semantic SDK
    When I execute the report action with selected record ids
    Then the SDK posts /web/action/report and presents the generated document

  Scenario: Multi-page PDF reports keep valid xref offsets, stream lengths and page counts
    Given a QWeb report with more than one page of lines
    When I render PDF
    Then every xref offset, stream length and page count is valid

  Scenario: PDF renderer resolution follows report.pdf.renderer and neutralization
    Given report.pdf.renderer and neutralization
    When the PDF renderer is resolved
    Then Odoo wkhtmltopdf is preferred only when allowed and available

  Scenario: wkhtmltopdf honours CSS layout, paperformat and pagination
    Given a paperformat and CSS page-break rules
    When wkhtmltopdf renders the QWeb report
    Then layout, header/footer and pagination are honoured

  Scenario: Hostile paperformat values stay bounded
    Given hostile paperformat values
    When a PdfPageFormat is resolved
    Then geometry and header text stay bounded

  Scenario: Declarative automatic reactivity wires the SDK reactive core through runtime views
    Given the installed web client
    When I inspect its reactive core and asset order
    Then declarative automatic reactivity is wired from SDK through runtime without DOM access in the SDK

  Scenario: JS asset routes are driven by the declared backend bundle manifest
    Given the installed web client and its web.assets_backend bundle
    When I serve SDK and runtime JS assets
    Then every served file comes from the manifest bundle without hardcoded module sets

  Scenario: Session info and version info endpoints expose the client data contract
    Given a full res-enabled runtime with the installed web application
    When I request GET /web/session/get_session_info and GET /web/webclient/version_info
    Then the session payload carries capability flags, is_regular_user, registry_hash, partner/profile fields, groups, view_info entries with display_name/icon/multi_record, companies with disallowed_ancestor_companies, currencies and version fields
    And the version payload carries server_version, server_version_info and server_serie

  Scenario: view_info follows the open ir.ui.view _get_view_info hook
    Given a full res-enabled runtime with the installed web application and a module hook adding card
    When I request session_info and call ir.ui.view _get_view_info and get_view_info
    Then view_info includes card with display_name, icon and multi_record and excludes qweb

  Scenario: Dataset call_kw path routes expose ORM web_* methods, capability queries and onchange
    Given a full res-enabled runtime with the installed web application
    When I post call_kw requests to /web/dataset/call_kw/<model>/<method>
    Then web_save, web_read, web_search_read and web_read_group return the Odoo ORM data contracts
    And has_group and has_access answer capability queries and onchange uses the model method signature

  Scenario: The client SDK implements RPC, ORM, session and error dispatch contracts
    Given the webclient source tree and the unified verification script
    When I inspect the semantic SDK modules and the executable data contract suite
    Then RPCError, rpcBus broadcasts, call_kw paths, ORM web_* methods, session capability caching and sequenced error handlers are implemented

  Scenario: The client SDK implements service plugins, the global bus and notification/dialog services
    Given the webclient source tree and the unified verification script
    When I inspect the service container, plugin manager, global event bus and notification/dialog plugins
    Then dependency-ordered startup, env.services, scoped plugins, useBus lifecycle and overlay dialogs are implemented

  Scenario: The webclient loads menus through /web/webclient/load_menus and the ir.ui.menu method
    Given an installed web application and menus with a multi-level app
    When I request GET /web/webclient/load_menus and call the ir.ui.menu load_web_menus method
    Then the web_menus payload carries root and menu fields, lifted app actions, actionPath, icon data URIs and default icon paths

  Scenario: Action descriptors, call_button and view descriptors follow the Odoo data contracts
    Given act_window actions with view bindings and view_id, a form view and a model button
    When I load actions and call button methods
    Then descriptors carry full act_window fields and ordered views without executable flags, server action runs return cleaned descriptors or false, and call_button returns cleaned action descriptors or false
    And load_views with toolbar and load_filters options exposes models, toolbar and irFilters, field metadata carries the full attribute family, and view_info entries expose display_name, icon and multi_record while excluding qweb

  Scenario: The client SDK implements menu loading, view descriptor normalization and call_button contracts
    Given the webclient source tree and the unified verification script
    When I inspect the menu service, view description normalization and call_button SDK
    Then web_menus caching, selectMenu/setCurrentMenu, ArchParser descriptors, descriptor models popping and call_button contracts are implemented

  Scenario: The client runtime implements OWL hooks, the QWeb compiler, keyed reconciliation and responsive layout
    Given the webclient source tree and the unified verification script
    When I inspect the component runtime, QWeb compiler, control panel template and responsive stylesheet
    Then OWL hooks, whitelist-checked cached templates, FormRenderer compilation, keyed t-key reuse, effect-driven state and compact/medium/wide responsive rules are implemented

  Scenario: The client view stack renders structural markup from QWeb templates
    Given the webclient source tree and the unified verification script
    When I inspect the search, list, kanban, graph, map and menu view templates and runtime
    Then facets, list rows, kanban cards, graph bars, map shapes and recursive menu entries render from QWeb templates with descriptor buttons and DOM patching

  Scenario: The client implements Odoo responsive breakpoints, small-screen view decisions and touch modality
    Given the webclient source tree and the unified verification script
    When I inspect the viewport observer, responsive stylesheet and application boot
    Then MEDIAS_BREAKPOINTS, isSmall, mobile_view_mode mapping, o_touch_device body class and small-viewport form reflow are implemented

  Scenario: Action dispatch honours mobile_view_mode on small viewports
    Given the webclient source tree and the unified verification script
    When I inspect the action dispatcher and action container
    Then mobileViewMode passes small-screen action overrides to openView and deep links or res_id keep precedence

  Scenario: The canonical registry enforces Odoo duplicate and missing key errors
    Given the webclient source tree and the unified verification script
    When I inspect the canonical registry and its runtime compatibility adapter
    Then duplicate add throws DuplicatedKeyError unless force is set and force preserves the prior sequence
    And missing get throws KeyNotFoundError unless a default value is provided

  Scenario: Field components, widget overrides and action handlers use canonical registry categories
    Given the webclient source tree and the unified verification script
    When I inspect the canonical registry, field resolution and action manager
    Then fields unifies field components and widget overrides with getFieldFromRegistry prefix resolution
    And action_handlers, form_compilers and view_widgets are the categories consumed by the runtime
    And field_components and renderers are absent from the canonical registry

  Scenario: Display formatters follow the Odoo 20 canonical formatter key contract
    Given the webclient source tree and the unified verification script
    When I inspect the formatter registry and its executable contract
    Then format_float_time delegates to formatDuration internally without registering duration as a key
    And formatBoolean returns empty markup while relation and properties keys share their canonical formatters

  Scenario: Notifications and dialogs follow the Odoo feedback service payload
    Given the webclient source tree and the unified verification script
    When I inspect the notification and dialog plugins and their overlay
    Then notifications default to warning with a 4000ms autoclose and dedupe any displayed message
    And dialogs resolve rootRef signals or functions while keeping the LIFO stack and modal-open class

  Scenario: The RPC layer enforces Odoo settings, cache, abort and error mapping
    Given the webclient source tree and the unified verification script
    When I inspect the semantic SDK RPC module and its executable contract suite
    Then rpc(url, params, settings) restricts settings to cache, silent, xhr and headers and rejects cache with xhr
    And RPCError carries model from data.params.model while 413, 502, non-JSON and aborts map to typed connection errors
    And RPCCache supports RAM and IndexedDB storage with maxAge, update, CLEAR-CACHES and router cache disable
    And RPC:REQUEST and RPC:RESPONSE broadcast data, settings and result or error

  Scenario: Field component selection supports canonical component and Odoo widget selectors
    Given the webclient source tree and the unified verification script
    When I inspect the arch compiler, form field binding and field resolution
    Then canonical component takes precedence over the widget compatibility adapter
    And both selector spellings resolve through getFieldFromRegistry on the canonical fields registry

  Scenario: Control panel and view switcher coordinate reactive state with actions and search
    Given the webclient source tree and the unified verification script
    When I inspect the control panel and view switcher components
    Then search and action updates invalidate reactive panel state without manual render calls
    And view-switcher entries, pager and hotkey switching stay synchronized with the active action

  Scenario: Search arch and query state follow the Odoo search surface contract
    Given the webclient source tree and the unified verification script
    When I inspect the search arch parser, search model and favorite menu category
    Then preSearchItems, sections and searchPanelInfo carry bounded search item types and reject dynamic code
    And ACL-scoped ir.filters favorites and query state serialize and restore without duplicate items
    And the canonical favoriteMenu category exposes entries honoring isDisplayed

  Scenario: Release identity is shared by Java Release, the version API and the client About dialog
    Given the checked-in Java Release class and the unified verification script
    When I request /web/webclient/version_info and /web/session/get_session_info
    Then both endpoints expose version 0.0.1, serie 0.0, product jodoo and edition community
    And the user menu About entry renders the same release identity from its QWeb template

  Scenario: Systray company switch updates the session's allowed_company_ids without changing uid
    Given a multi-company user with the installed web application
    When the session switches to an allowed company through /web/session/switch_company
    Then current_company and user_context.allowed_company_ids reflect the selected company
    And a company outside res.users.company_ids is rejected

  Scenario: Home hides the grid app switcher and offers the Applications top-level menu
    Given an installed web application
    When I request GET /web/apps and the catalog view for ir.module.module
    Then Applications is the only web top-level menu opening the addon catalog with Activate and Deactivate buttons
    And the home hides the grid app switcher while concrete apps show it

  Scenario: A built-in default app icon backs root menus and ir.module.module rows
    Given an installed web application
    When I request the built-in default app icon and a root menu without icon data
    Then the default icon is served as a PNG and used for root menus and addon rows

  Scenario: Onchange, error dispatch and action context keys follow the Odoo 20 client contracts
    Given the webclient source tree and the unified verification script
    When I inspect the onchange manager, error dispatcher and action context forwarding
    Then onchange uses the canonical four-argument model call with field context and dispatches dialog and notification warnings without concatenation
    And ConnectionLostError requeues while other errors undo applied changes
    And error dispatch uses Odoo 20 handler names and sequences, full dotted dialog keys and the global error service plugin
    And action context forwarding applies the exact Odoo 20 CTX_KEY_REGEX and strips embedded-action keys

  Scenario: load_views honours the Odoo 20 get_views options and scope
    Given partner views and field metadata
    When I request load_views with toolbar, load_filters, action_id, embedded_action_id, embedded_parent_res_id, mobile and debug options
    Then the response options echo the requested flags and scoped identifiers
    And invalid integer options are rejected and only context.lang and *_view_ref keys reach the view loader

  Scenario: The webclient is authored as native ES modules behind one entry per layer
    Given the webclient source tree and the unified verification script
    When I inspect the SDK, runtime and app modules, the shell script tags and the asset order tables
    Then every layer module declares explicit static imports and named exports through one ES module entry
    And the shell loads the SDK, runtime and app entries as module scripts with strict CSP
    And globalThis.jodooSDK and globalThis.jodooRuntime remain compatibility facades
