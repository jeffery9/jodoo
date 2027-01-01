# JDM model class auto-conversion: declarative ModelDef contributions are
# projected into compilable JDM model class Java source and can be compiled back
# through ModelClassCompiler without changing the ModelDef IR.

Feature: JDM model class auto-conversion
  As an addon author migrating declarative ModelDef declarations
  I want an automatic tool that generates JDM model class source
  So that static _name/_inherit attributes, fields.* descriptors and method metadata stay equivalent

  Scenario: JDM-CONV-001 declarative ModelDef projects onto static attributes and field descriptors
    Given a declarative ModelDef with model flags, sql constraints, inheritance, delegation and field modifiers
    When the converter generates JDM model class source
    Then the source declares static _name, _inherit, flags, _sql_constraints and _inherits
    And every field uses the matching fields factory and descriptor modifier chain

  Scenario: JDM-CONV-002 generated JDM source compiles back to equivalent FieldDef metadata
    Given generated JDM model class source for a declarative ModelDef
    When the source is compiled with javac and passed to ModelClassCompiler
    Then the compiled ModelDef carries the same fields, modifiers, flags, constraints and delegates

  Scenario: JDM-CONV-003 relation comodels resolve to typed classes when mapped and model-name factories otherwise
    Given relational fields whose comodels are mapped to Java classes and unmapped comodels
    When the converter generates source for both cases
    Then mapped comodels emit typed Class references with imports
    And unmapped comodels emit string-based relation factories with warnings

  Scenario: JDM-CONV-004 method metadata projects onto annotated Java method stubs
    Given a declarative ModelDef with onchange, depends, constraints, private, readonly, ondelete and kwargs methods
    When generated stubs are compiled through ModelClassCompiler
    Then the compiled ModelDef preserves the annotated method metadata

  Scenario: JDM-CONV-005 JSON declarative defs convert in batch and strict mode reports non-projectable metadata
    Given a JSON array of declarative ModelDefs encoded by DeclarativeModelDefCodec
    When the converter generates classes in batch and in strict mode
    Then generated classes share consistent names and typed intra-batch relations
    And strict mode rejects non-projectable Java method layers with a diagnostic
