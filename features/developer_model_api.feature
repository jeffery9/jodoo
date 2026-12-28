# R51 typed Java developer model API (JDM): developer model classes project onto
# the existing ModelDef/FieldDef/Method IR and ORM runtime without a second
# Registry, metadata model or dispatch path. Requirement ids map 1:1 to scenarios.

Feature: Typed Java developer model API
  As an addon author
  I want typed Java model classes, fields and business methods
  So that model declarations compile into the existing metadata IR and ORM runtime

  Scenario: JDM-NAMING-001 model declaration types and base class stay distinct
    Given the developer model API package and the recordset base class
    When the model declaration types and base class are inspected
    Then no model annotations exist and the base class is abstract
    And developer model classes extend the recordset base while declaring static _name or _inherit

  Scenario: JDM-API-001 static _name classes compile to existing ModelSpec and FieldDef metadata
    Given a fixture addon declaring static _name model classes with fields, rec_name, abstract flag and prototype parents
    When the addon is installed through ModuleManager
    Then the composed models expose the declared fields, rec_name, mixin flag and inherited fields from ModelDef metadata
    And model instances hold no persisted state; records live only in Env and the store

  Scenario: JDM-API-002 static _inherit classes compile to additive extension fields and method layers
    Given a fixture addon declaring a static _inherit class targeting res.partner with an additive field and methods
    When the addon is installed and later uninstalled
    Then the target gains the field and method layers while remaining owned by the core, and uninstall withdraws only the extension delta

  Scenario: JDM-API-003 model classes declare Odoo static _name, _inherit, _inherits and model flags
    Given model classes declaring static _name, _inherit, _inherits and model flag attributes
    When the addon is installed and later uninstalled
    Then new models, extensions, prototype parents, mixins, delegates and flag metadata compose while malformed attributes fail before publication

  Scenario: JDM-FIELD-001 static Field descriptors are immutable and named by identifier
    Given model classes declaring static Field descriptors as their ORM field identifiers
    When descriptors are modified and model classes are compiled
    Then each descriptor is named by its Java static identifier, modifiers return new descriptors, and invalid field identifiers fail activation

  Scenario: JDM-FIELD-002 descriptor factories map to FieldTypes and runtime values
    Given descriptors from every fields factory with the documented modifiers
    When they are compiled into FieldDef metadata and read through typed recordsets
    Then each FieldType, modifier attribute and Java value type matches the specification table

  Scenario: JDM-METHOD-001 public methods map to RECORD and MODEL layers with invalid methods rejected
    Given model classes with public instance methods, public static Env methods, helpers, Object overrides and invalid public methods
    When the classes are compiled at activation
    Then public instance methods become RECORD layers, static Env methods become MODEL layers, helpers and Object methods are excluded
    And overloaded public methods and invalid CRUD base method declarations are rejected with IllegalArgumentException

  Scenario: JDM-METHOD-002 Java method layers dispatch through existing MethodSpec Call and RPC paths
    Given an installed model class declaring RECORD and MODEL methods with typed parameters
    When the methods are invoked through Env, Record.call, JSON-RPC and the webclient dataset endpoint
    Then results match direct calls, MODEL methods receive an injected Env, and arity or type errors raise IllegalArgumentException

  Scenario: JDM-RS-001 env.of returns a ModelSet bound to the same Env and rejects invalid classes
    Given an installed static _name model class, a static _inherit extension class, an undeclared class and a missing model
    When env.of is called on each class
    Then the valid ModelSet shares the Env identity, uid, ACL and pinned generation while invalid classes raise IllegalArgumentException

  Scenario: JDM-RS-002 typed browse create search get set and iteration honour ORM and CRUD overrides
    Given an installed model with CRUD create and search overrides and accessible records
    When a ModelSet browses, creates, searches, gets, sets and iterates records
    Then values convert per FieldType, overrides run, ACL is enforced, invalid ids and relation writes are rejected and empty results are empty recordsets

  Scenario: JDM-EXT-001 invokeSuper delegates only during layer dispatch through Call.invokeSuper
    Given an installed static _inherit extension whose method delegates with invokeSuper and a direct Java call boundary
    When the method is called through layer dispatch and through a direct Java call
    Then layer dispatch reaches the base layer through Call.invokeSuper while direct Java calls raise IllegalStateException and Java super bypasses layers

  Scenario: JDM-EXT-002 multi-addon layer order follows install topology and uninstall withdraws only own layers
    Given two addons installed in dependency order where multiple static _inherit classes extend the same model method
    When the method is invoked and then the later addon is uninstalled
    Then layers run in module and declaration order with invokeSuper and uninstall withdraws only that addon's layers and owned models

  Scenario: JDM-META-001 discovery is explicit and validation fails before generation publication
    Given addons listing model classes through AddonCode.modelClasses and manifest model_classes, unlisted classes and an invalid addon
    When the valid addons and the invalid addon are installed
    Then only explicitly listed classes are registered in order and invalid classes fail activation with IllegalArgumentException without changing the generation

  Scenario: JDM-META-002 contributions enter ModelDef Registry generations with pinning uninstall and codec compatibility
    Given an installed addon publishing model classes and an Env pinned to that generation
    When a new generation is published and the addon is uninstalled
    Then the pinned Env keeps its generation, uninstall withdraws owned models layers and records, and DeclarativeModelDefCodec omits method adapters

  Scenario: JDM-CONSTRAINT-001 model-class constraints compile and enforce through the existing constraint layer
    Given model classes annotating public instance methods with Constraint watching fields
    When the classes are compiled and records are created or written
    Then ModelDef constraints are registered for both new-model and extension classes
    And invalid constraint declarations fail before generation publication
    And constraint rejection rolls back the record while valid records persist

  Scenario: JDM-INHERITS-001 model classes delegate fields through inherits links
    Given a model class declaring static _inherits entries mapping delegate models to local many2one links
    When the class is compiled and records are created, read and written
    Then delegate fields are exposed as proxy fields and read and written through the link
    And invalid inherits declarations fail before generation publication

  Scenario: JDM-COMPUTE-001 Java compute methods evaluate stored and non-stored fields through method layers
    Given model classes declaring fields computed by public instance Java compute methods with dependencies
    When records are created, written and read
    Then stored computes run through flush in dependency order while non-stored computes evaluate on read
    And fields_get reports compute metadata and invalid compute declarations fail activation

  Scenario: JDM-COMPUTE-002 @depends declares compute dependencies on Java compute methods
    Given model classes annotating compute methods with @depends and invalid depends declarations
    When records are created and dependencies change through the ORM
    Then annotated dependencies trigger and rank stored and non-stored computes, metadata exposes them, and invalid declarations fail activation

  Scenario: JDM-RELATION-001 typed relation accessors return comodel recordsets and single many2one records
    Given an installed model with many2one, one2many and many2many relation fields bound to comodel classes
    When typed relation accessors are called on records
    Then many2one accessors return the comodel record or null while related accessors return typed ModelSets for all relation kinds
    And non-relational fields, fields without a comodel class and empty relations are handled explicitly

  Scenario: JDM-CRUD-001 model classes may declare CRUD base method overrides that delegate with invokeSuper
    Given a model class declaring public instance create, write, unlink and search overrides
    When records are created, written, unlinked and searched through CRUD entry points
    Then the Java layers run through the existing CRUD method chain and invokeSuper reaches the base ORM layer
    And static CRUD declarations are rejected

  Scenario: JDM-MODEL-ATTR-001 static model attributes expose _transient, _immutable and _rec_names_search flags
    Given model classes declaring _transient, _transient_max_hours, _transient_max_count, _immutable and _rec_names_search
    When the addon is installed and records are created, written, unlinked, vacuumed and searched
    Then ModelDef flags compose into Registry metadata and existing transient, immutable and name_search behaviors apply
    And invalid flag values or incompatible flag combinations fail activation

  Scenario: JDM-SCHEMA-001 model API schema generation exposes fields, methods, constraints and annotation metadata
    Given an installed developer model class with fields, methods, constraints, relations and annotations
    When the model API schema is generated through the Java API and JSON-RPC
    Then the schema lists field metadata, method kinds, constraints, relation metadata and annotation metadata
    And unknown models are rejected and the generated document is valid JSON

  Scenario: JDM-FIX-COMPUTE-001 void compute methods batch, recompute in rank order and support static _inherit overrides
    Given a model declaring void self-assigning compute methods, a multi-level compute chain and a static _inherit compute override
    When records are created, written in batch and read
    Then void compute methods run once per flush batch and store assigned values while non-stored void computes evaluate on read
    And dependent computes run in dependency rank order and static _inherit compute methods wrap the base layer through invokeSuper

  Scenario: JDM-FIX-CRUD-001 all CRUD base overrides compose through typed accessors, ModelSet helpers and static _inherit stacking
    Given a model class overriding every CRUD base method, an unoverridden model class and a model class with a three-parameter name_search override
    When typed accessors, ModelSet helpers, CRUD entry points and direct method invocation run
    Then get, set, write, unlink, read, search, searchCount, searchRead, readGroup, nameGet and nameSearch flow through the Java override chain or fall back to Env without overrides
    And three- or four-parameter name_search overrides accept either call arity while static _inherit layers compose in install order and invalid CRUD parameter counts fail compilation

  Scenario: JDM-FIX-REL-001 typed relation accessors validate existence and typed write helpers enforce comodel and Env identity
    Given installed models with typed relation fields
    When relation accessors and write helpers receive existing, missing, wrong-comodel and foreign-Env values
    Then missing comodel records and mismatched models or Envs raise IllegalArgumentException
    And typed write helpers set and clear many2one and x2many links

  Scenario: JDM-FIX-SCHEMA-001 schema generation exposes standard JSON Schema semantics and every declaration source
    Given installed model classes with static _inherit extensions from multiple addons
    When the schema is generated through the Java API
    Then the schema embeds JSON Schema dialect and record payload schemas with type, required and extension metadata
    And annotation_sources lists every contributing model and extension declaration and unknown models fail with IllegalArgumentException

  Scenario: JDM-FIX-REENTRY-001 read overrides are reentrancy safe, ModelSet exposes all read helpers and inherited compute methods resolve
    Given a read override whose body calls typed getters, model classes inheriting Java compute methods from public and package-private non-model parents and a non-stored void compute
    When records are read through typed accessors, getRaw, ModelSet searchRead readGroup nameSearch and batch reads
    Then active read overrides never recurse, getRaw bypasses the override and the ModelSet helpers route through CRUD layers
    And non-stored void computes evaluate once per read batch and inherited parent compute methods compile and run

  Scenario: JDM-FIX-SIGNATURE-001 CRUD overrides and compute methods validate parameter types and return types at compile time
    Given model classes with CRUD overrides using wrong parameter types or return types and compute methods returning incompatible types
    When the model classes are compiled
    Then compilation fails with IllegalArgumentException naming the method and the incompatible type

  Scenario: JDM-FIX-ADMIN-001 schema documents declare json_schema_dialect and the admin surface exposes no JDM page route or jdm_schema action
    Given installed model classes and the admin HTTP surface
    When schema metadata is generated and the removed admin JDM route and action are requested
    Then metadata declares json_schema_dialect while only embedded json_schema payloads carry $schema
    And the admin surface rejects jdm_schema and the /admin/jdm route is unknown

  Scenario: JDM-COMPAT-001 existing addon dynamic meta-model and transport APIs stay compatible
    Given existing AddonCode declarations, dynamic ModelDef builders, meta-model mutations and RPC and webclient transports
    When they run alongside Java model classes
    Then existing AddonCode contributions, dynamic definitions, fields_get and call_kw contracts remain unchanged

  Scenario: JDM-COMPAT-002 implementation uses pure JDK reflection without code generation or browser changes
    Given the new developer model API production sources and browser assets
    When the sources are inspected and the test suite runs
    Then only JDK reflection and existing core APIs are used with no third-party dependency or code generation and the web client assets remain unchanged
