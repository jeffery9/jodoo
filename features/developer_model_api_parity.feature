# JDM Odoo ORM parity specification (Phase 1, Phase 2, Phase 3 and implemented Phase 4 scenarios).
# Requirement ids JDM-PARITY-* map 1:1 to docs/DEVELOPER-MODEL-API.md §9.4
# and to scenarios below. Later phases add their scenarios in this file when implemented.

Feature: Typed Java developer model API Odoo ORM parity
  As an addon author
  I want typed Java ORM declarations, recordsets, relations and method adaptation
  So that core Odoo ORM concepts are expressible without dropping to raw maps and lists

  Scenario: JDM-PARITY-DECL-001 model fields inherit through non-model Java superclasses
    Given model classes extending a non-model Java superclass declaring static Field descriptors
    When the classes are compiled and an invalid duplicate or shadowed field is declared
    Then base fields precede subclass fields in composed metadata and duplicates fail activation

  Scenario: JDM-PARITY-DECL-002 static _inherit declares additive model attributes and rejects conflicts
    Given a static _inherit extension declaring non-structural model attributes and a conflicting extension
    When the addon is installed and the conflicting extension is composed
    Then the target gains the attributes while a conflicting singleton attribute fails before publication

  Scenario: JDM-PARITY-DECL-003 models apply a validated default order on search
    Given a model declaring a default order over stored fields and an invalid order declaration
    When records are searched with and without an explicit order
    Then default order applies with deterministic id tie-breaks, explicit order overrides it, and invalid order fails activation

  Scenario: JDM-PARITY-DECL-006 parentStore validates and maintains parent_path
    Given a model declaring parentStore with a self-referential parent_id, a model declaring parentStore with an explicit _parent_name field, and invalid or extension-changing parentStore and _parent_name declarations
    When records are created, moved and unlinked on Memory and JDBC stores
    Then parent_name defaults to parent_id or uses the declared field, parent_path is added and maintained for that hierarchy, hierarchy domains agree across stores, and invalid or extension-changing declarations fail before publication

  Scenario: JDM-PARITY-DECL-007 description is exposed as model metadata
    Given a model declaring a description
    When the model is introspected and its API schema is generated
    Then the description appears in both projections without changing runtime behavior

  Scenario: JDM-PARITY-FIELD-002 field metadata attributes validate and project
    Given fields declaring help, index, copy, domain and context attributes plus malformed attribute values
    When metadata is compiled, introspected and projected to schema
    Then all five attributes round-trip through fields_get and schema while malformed values fail before publication

  Scenario: JDM-PARITY-FIELD-003 typed temporal, reference, priority and properties helpers round-trip
    Given date, datetime, reference, priority and properties fields with valid and malformed values
    When typed accessors and factories read, write and parse values
    Then values convert with explicit IllegalArgumentException on malformed input and storage and wire formats stay unchanged

  Scenario: JDM-PARITY-FIELD-005 ondelete SET_DEFAULT writes field defaults on unlink
    Given referencing fields declaring ondelete SET_DEFAULT and scalar fields attempting it
    When referenced records are unlinked
    Then referencing fields receive their declared default, triggers run inside the transaction, and scalar declarations fail

  Scenario: JDM-PARITY-FIELD-008 callable default methods populate create and defaultGet
    Given a field with defaultMethod and static methods with invalid signatures
    When records are created and defaults are requested with context overrides and ACL
    Then the method runs inside Env honouring context overrides and field visibility while metadata exposes only the method name

  Scenario: JDM-PARITY-RS-001 typed recordsets expose collection algebra
    Given typed recordsets with existing deleted and foreign values
    When ensureOne, exists, filtered, filteredDomain, mapped, sorted, union, intersect and subtract are called
    Then results preserve order, Env, model and typed class while mismatched operands raise explicit errors

  Scenario: JDM-PARITY-RS-002 copy duplicates records through the copy layer with rollback
    Given a model with copy false fields, relations, defaults and an overridable copy method
    When a record or recordset is copied with defaults and with a failing default
    Then copied fields, child records and relations follow copy semantics, the override chain runs, and failures roll back fully

  Scenario: JDM-PARITY-RS-003 typed metadata facades route through method layers
    Given a model exposing defaultGet, nameCreate and fieldsGet overrides and base semantics
    When the typed facades and RPC dispatch are called with context defaults and ACL
    Then base results match existing shapes and overrides delegate through invokeSuper

  Scenario: JDM-PARITY-RS-004 atomic batch creation supports single and list shapes
    Given models with create and createMulti overrides and invalid batch payloads
    When Env.createMulti, ModelSet.create(List) and RPC create with map and list shapes are called
    Then batches are atomic and ordered, overrides run per item or through the batch layer, and non-map items fail cleanly

  Scenario: JDM-PARITY-RS-005 typed value accessors guard multi-record sets
    Given empty, single and multi-record typed recordsets
    When new value-singleton accessors and ensureOne/id are called
    Then multi-record access fails naming the count while legacy get, getRaw and set keep their documented behaviour

  Scenario: JDM-PARITY-RS-006 fetch and searchFetch warm the existing read path
    Given a model with a counting read override and typed search
    When fetch and searchFetch are called
    Then fields are warmed through the existing read path without persisting or adding a second cache

  Scenario: JDM-PARITY-FIELD-001 related fields evaluate paths and recompute stored values
    Given non-stored and stored related fields, proxy relations and invalid related declarations
    When source records change through direct and reverse relation writes
    Then related values evaluate through existing paths, stored related recomputes on dependency changes, and invalid paths fail before publication

  Scenario: JDM-PARITY-FIELD-004 Command factories execute x2many commands in order
    Given typed Command values, command tuples and invalid command inputs on one2many and many2many fields
    When commands are executed through create, write and set
    Then all codes mutate relations and targets in order with rollback, inverse sync and ondelete semantics, and invalid or foreign commands fail explicitly

  Scenario: JDM-PARITY-METH-001 rich arguments, typed record parameters and @Kwargs dispatch
    Given methods accepting JSON values, typed Record and ModelSet parameters and a trailing @Kwargs map
    When invoked through Java calls, RPC positional args and callKw kwargs
    Then numeric narrowing is checked, records bind to the caller Env or fail, kwargs forward to @Kwargs and non-empty kwargs without it fail explicitly

  Scenario: JDM-PARITY-METH-002 canonical method layers cover helper lifecycle methods
    Given model classes overriding copy, default_get, name_create, fields_get, create_multi, _read_group and four-argument onchange layers
    When typed facades and RPC dispatch call them and invalid declarations are compiled
    Then layers run with invokeSuper base fallback, read_group reaches _read_group, camelCase aliases canonicalize, legacy three-argument onchange layers compose, and invalid signatures fail compilation

  Scenario: JDM-PARITY-FIELD-006 inverseMethod writes computed fields back with validation and rollback
    Given computed fields declaring inverseMethod and invalid inverse declarations
    When the computed field is written through the ORM
    Then the inverse method receives the assigned value inside the Env transaction, re-entry fails explicitly, failures roll back all writes, and metadata exposes the inverse method name

  Scenario: JDM-PARITY-ONCHANGE-001 ORM onchange core, typed facade and @Onchange staged overlay compose
    Given models declaring @Onchange methods, four-argument and legacy three-argument onchange layers and invalid onchange declarations
    When typed ModelSet.onchange with ids, changes, field names and fields spec and the web onchange service evaluate unsaved values
    Then staged values compose deterministically without persistence or automation, ACL filters input and output, and declarations fail before publication

  Scenario: JDM-PARITY-QRY-001 full Odoo 20 domain operator matrix agrees on Memory and JDBC
    Given models with scalar, relational and x2many fields and comodel record rules
    When domains using every Odoo 20 operator including =like, not =like, =ilike, not =ilike, =?, any, not any, any!, not any! and access are evaluated on Memory and JDBC stores
    Then results agree on both stores with null and case-folding semantics, any! bypasses comodel record rules, and invalid operators or operand arity fail explicitly

  Scenario: JDM-PARITY-QRY-003 arbitrary metadata-validated dotted paths and nested domains agree across stores
    Given models with stored many2one chains, related fields, proxy fields, one2many relations and self-referential hierarchies
    When domains and orders traverse metadata-valid dotted relation paths beyond three hops and nested any domains at arbitrary depth
    Then metadata-valid paths evaluate identically on Memory and JDBC stores with depth-bounded explicit failures for invalid segments, cycles and excessive depth, while domains valid within the former three-hop limit keep their behavior

  Scenario: JDM-PARITY-QRY-002 read_group date/time granularity, number properties, ranges and timezone agree across stores
    Given models with date and datetime fields, language week_start records and records on month, quarter, year and timezone edges
    When read_group and property domains use day, week, month, quarter and year granularities, date number properties, __range bounds and context tz and lang
    Then group labels, ranges, domains, counts and aggregates are deterministic, identical on Memory and JDBC stores, honor valid IANA timezones and language week_start with UTC fallback for invalid tz, and invalid granularities or fields fail explicitly

  Scenario: JDM-PARITY-QRY-004 formatted_read_group and formatted_read_grouping_sets expose formatted labels and grouping sets
    Given models with date and datetime records and a model overriding the formatted read group CRUD layers
    When formatted_read_group and formatted_read_grouping_sets run through the typed facade, the CRUD override chain and RPC dispatch
    Then date and datetime granularity labels are formatted while __range, __domain, __count and aggregates match read_group on Memory and JDBC, grouping sets return one result per set, and malformed declarations or inputs fail explicitly

  Scenario: JDM-PARITY-FIELD-007 custom field search methods and exact domains over non-stored fields
    Given models with stored, non-stored computed, non-stored related and stored related fields and fields declaring searchMethod, plus invalid search declarations
    When search, searchCount, searchRead, readGroup, nameSearch, ordering, grouping and any relation subdomains evaluate those fields on Memory and JDBC
    Then search methods replace the field predicate, non-stored fields evaluate exactly with matching Memory and JDBC results, fields_get capability flags reflect supported operations, and invalid names, signatures, returns or dotted search-method leaves fail explicitly

  Scenario: JDM-PARITY-DISPLAY-001 automatic display_name, overridable compute and search methods and legacy name_get alias
    Given models with default display_name, custom _compute_display_name and _search_display_name methods, a model without a rec_name field, and invalid display name declarations
    When display_name is read, searched, sorted, grouped, introspected and reached through name_get, name_search and RPC
    Then display_name defaults to _rec_name or id, custom compute and search layers replace the default behavior, name_search uses _rec_names_search and _search_display_name consistently, metadata exposes display_name, and invalid declarations fail compilation

  Scenario: JDM-PARITY-RS-007 recordset and environment parity helpers
    Given stored records, pseudo-records, audit metadata, access controls and environment identities
    When grouped, mapped, sorted, newRecord, update, getMetadata, modified, flush and invalidate, access checks, env switches and environment properties including execute_query are called
    Then helpers preserve ACL, Env identity, pinned generation and existing dispatch behavior while invalid inputs fail explicitly

  Scenario: JDM-PARITY-METH-003 method decorators for context computes, unlink guards, RPC privacy and read-only calls
    Given models declaring @depends_context computes, @ondelete guards with at_uninstall flags, @Private and @Readonly methods and invalid decorator declarations
    When computes are read under changing contexts, unlink guards run on unlink and module uninstall, and private or readonly methods are called through Java and RPC
    Then context-key changes recompute non-stored values, guards block unlink and honor at_uninstall, private methods reject RPC, readonly RPC writes fail, and invalid declarations fail before publication

  Scenario: JDM-PARITY-DECL-004 opt-in log_access audit fields
    Given models declaring _log_access true and false, including an additive extension enabling it, plus required, computed and audit-field declarations
    When records are created, written, copied and read through Java and RPC by regular and superuser environments
    Then enabled models expose readonly create_uid, write_uid, create_date and write_date fields, stamp acting uid and time on create and write, reject caller audit writes unless sudo or system, expose audit metadata, and leave disabled models and existing required, computed and constraint behavior unchanged

  Scenario: JDM-PARITY-DECL-005 declarative unique constraints
    Given models declaring single-field, composite, computed-field and extension-level _sql_constraints plus nullable fields
    When records are created, written, copied and batch-created through Java, RPC and JDBC including concurrent writers
    Then duplicate keys are rejected with the declared message and full rollback, null components allow duplicates, self-writes succeed, and metadata exposes the constraints

  Scenario: JDM-PARITY-SCHEMA-001 fields_get access filtering, attributes filter and metadata closure
    Given models with readable and group-restricted fields, read-only and read-write ACLs, custom AccessControl writability and full parity metadata
    When fields_get is called through Env, typed ModelSet, CRUD overrides and RPC with allfields, attributes and caller identities, and ModelIntrospector and ModelApiSchema are inspected
    Then unreadable fields are omitted, fields the caller cannot write report readonly true, attributes restrict each field's metadata, all model, field, constraint and capability metadata is exposed consistently, and schema shapes stay compatible

  Scenario: JDM-PARITY-COMPAT-001 backward-compatible defaults and contracts
    Given legacy models and existing public APIs that do not opt into new parity defaults
    When models, records, methods, RPC payloads, schema and codec are exercised through existing entry points
    Then existing defaults, payload shapes, declaration APIs and behaviors remain unchanged and new parity semantics stay additive or opt-in

  Scenario: JDM-PARITY-COMPAT-002 architectural invariants audit
    Given the JDM core and parity implementation sources and runtime
    When dependencies, codegen, serialization, ACL paths, rollback boundaries and hostile inputs are audited
    Then all parity behavior flows through ModelDef, FieldDef, Method, Registry, Env, Store, AccessControl and Call dispatch with no codegen, proxies, third-party dependencies, method-body serialization or side stores, failures roll back without changing Registry generations or data, and hostile inputs fail explicitly
