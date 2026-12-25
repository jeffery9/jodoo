Feature: Geospatial information support
  As a SolidCraft application developer
  I want geometry values, spatial predicates, spatial candidates, map views and geocoding in the core
  So that location-based domains and maps share ORM ACL, transaction and neutralization guarantees

  Scenario: WKT and GeoJSON codecs round-trip with SRID and reject hostile coordinates
    Given WKT and GeoJSON representations of points, lines and polygons
    When valid geometries are parsed and serialized
    Then canonical WKT and GeoJSON round-trip with explicit SRID
    And hostile coordinates, unclosed rings, oversized payloads and SRID mismatches are rejected

  Scenario: Spatial domain operators evaluate exactly and narrow JDBC candidate SQL
    Given a model with GEOMETRY fields and records in MemoryStore and JDBC stores
    When searches use geo_intersects, geo_within, geo_contains and geo_distance_lt domains
    Then exact Java predicates agree on both stores
    And JDBC candidate bounds narrow the query with bound bbox parameters and never push LIMIT

  Scenario: Spatial index follows Env undo/commit and ACL and masking apply
    Given geometry records created through Env with spatial index maintenance
    When a transaction fails and rolls back, and a restricted user reads a masked geometry field
    Then the spatial index matches the restored rows
    And ACL and dynamic field masking are enforced

  Scenario: Map view arch validation uses a controlled tile-source allowlist
    Given a map view arch with geo_field and named tile source
    When valid and hostile arch attributes are validated
    Then only allowlisted named sources pass and external URLs or invalid coordinates are rejected

  Scenario: Geocoding routes through R33 channels and is blocked by R34 neutralization
    Given a scripted geocoding channel registered with the message service
    When addresses are geocoded and coordinates are reverse geocoded
    Then each call is audited through message receipts
    And neutralized databases block both directions before any channel call

  Scenario: read_group bounding-box aggregates and meta-model geometry metadata survive reload
    Given geometry records and a dynamically declared geometry field
    When read_group computes a bbox aggregate and the meta model reloads
    Then the union bounding box is returned and SRID and geometry type remain active
