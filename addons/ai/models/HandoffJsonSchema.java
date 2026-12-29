package jodoo.addons.ai.models;

import jodoo.core.store.Json;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Bounded JSON Schema 2020-12 validator for handoff page grants and result
 * contracts (JAH-PAGE-004). No third-party parser is used: the validator
 * accepts the bounded keyword subset required by the specification and rejects
 * unsupported validation keywords explicitly instead of silently ignoring them.
 */
public final class HandoffJsonSchema {
    public static final String DIALECT = "https://json-schema.org/draft/2020-12/schema";
    public static final Set<String> ACTIONS = Set.of(
            "search", "read", "create", "write", "unlink", "search_read", "search_count",
            "read_group", "name_search", "name_create", "onchange", "default_get",
            "fields_get", "call", "server_action", "attachment");

    private static final Set<String> TYPES = Set.of(
            "object", "array", "string", "number", "integer", "boolean", "null");
    private static final Set<String> ANNOTATIONS = Set.of(
            "$schema", "$id", "$comment", "title", "description", "default", "examples",
            "format", "deprecated", "readOnly", "writeOnly");
    private static final Set<String> KEYWORDS = Set.of(
            "type", "required", "properties", "additionalProperties", "items", "enum",
            "const", "minItems", "maxItems", "minLength", "maxLength", "minimum",
            "maximum", "exclusiveMinimum", "exclusiveMaximum", "pattern", "uniqueItems",
            "allOf", "anyOf", "oneOf", "not", "$defs", "$ref");
    private static final int MAX_SCHEMA_DEPTH = 32;
    private static final int MAX_SCHEMA_NODES = 2000;
    private static final int MAX_VALUE_DEPTH = 64;
    private static final int MAX_PATTERN_LENGTH = 512;

    private static final String GRANT_SCHEMA_JSON = """
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "type": "object",
              "required": ["authorization_details"],
              "additionalProperties": false,
              "properties": {
                "$schema": {"const": "https://json-schema.org/draft/2020-12/schema"},
                "authorization_details": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "required": ["type", "model", "actions"],
                    "additionalProperties": false,
                    "properties": {
                      "type": {"const": "jodoo.model"},
                      "model": {"type": "string", "pattern": "^[a-z][a-z0-9_]*(\\\\.[a-z][a-z0-9_]*)*$"},
                      "actions": {"type": "array", "minItems": 1, "items": {"enum": ["search", "read", "create", "write", "unlink", "search_read", "search_count", "read_group", "name_search", "name_create", "onchange", "default_get", "fields_get", "call", "server_action", "attachment"]}},
                      "domain": {"type": "array"},
                      "fields": {"type": "array", "minItems": 1, "items": {"type": "string", "pattern": "^[a-z][a-z0-9_]*$"}},
                      "companies": {"type": "array", "minItems": 1, "items": {"type": "integer", "minimum": 1}}
                    }
                  }
                }
              }
            }
            """;

    private static final String DESCRIPTOR_SCHEMA_JSON = """
            {
              "$schema": "https://json-schema.org/draft/2020-12/schema",
              "type": "object",
              "required": ["page_id", "version", "delivery_ref", "modes", "expires_at"],
              "additionalProperties": false,
              "properties": {
                "page_id": {"type": "integer", "minimum": 1},
                "version": {"type": "integer", "minimum": 1},
                "delivery_ref": {"type": "string", "minLength": 16, "maxLength": 512},
                "modes": {"type": "array", "minItems": 1, "maxItems": 2, "uniqueItems": true,
                          "items": {"enum": ["embed", "url"]}},
                "expires_at": {"type": "string", "minLength": 20, "maxLength": 40},
                "channel": {"type": "string", "minLength": 1, "maxLength": 64}
              }
            }
            """;

    private HandoffJsonSchema() {}

    /** Validates a page grant and returns its canonical JSON string. */
    public static String validateGrant(String grantJson) {
        Object parsed = parse(grantJson, "page grant");
        if (!(parsed instanceof Map<?, ?> root))
            throw new IllegalArgumentException("page grant must be a JSON object");
        if (!(root.get("authorization_details") instanceof List<?> entries))
            throw new IllegalArgumentException(
                    "page grant requires an authorization_details array");
        int index = 0;
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> map))
                throw new IllegalArgumentException(
                        "page grant entry #" + index + " must be an object");
            rejectWildcards(map, index);
            validateGrantDomain(map.get("domain"), index);
            index++;
        }
        Object schema = Json.parse(GRANT_SCHEMA_JSON);
        validateSchema(schema);
        validateValue(schema, parsed, cast(schema), 0, "$");
        return Json.stringify(parsed);
    }

    /** Validates a Handoff Page descriptor and returns its canonical JSON string. */
    public static String validateDescriptor(Map<String, Object> descriptor) {
        if (descriptor == null)
            throw new IllegalArgumentException("page descriptor is required");
        Object parsed = parse(Json.stringify(descriptor), "page descriptor");
        Object schema = parse(DESCRIPTOR_SCHEMA_JSON, "page descriptor schema");
        validateSchema(schema);
        validateValue(schema, parsed, schema instanceof Map<?, ?> m ? cast(m) : null, 0, "$");
        if (parsed instanceof Map<?, ?> row && row.get("expires_at") instanceof String expiresAt) {
            try {
                OffsetDateTime.parse(expiresAt);
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException(
                        "page descriptor expires_at must be an RFC 3339 date-time");
            }
        }
        return Json.stringify(parsed);
    }

    /** Validates a result contract JSON Schema 2020-12 document and returns its canonical JSON. */
    public static String validateResultContract(String contractJson) {
        Object parsed = parse(contractJson, "result contract");
        validateSchema(parsed);
        if (parsed instanceof Map<?, ?> schema) {
            Object type = schema.get("type");
            if (type != null && !typeAllowsObject(type))
                throw new IllegalArgumentException(
                        "result contract must accept an object completion payload");
        }
        return Json.stringify(parsed);
    }

    /** Validates a completion payload against the stored result contract. */
    public static void validateCompletion(String contractJson, Object payload) {
        if (!(payload instanceof Map<?, ?>))
            throw new IllegalArgumentException("completion payload must be a JSON object");
        Object contract = parse(contractJson, "result contract");
        validateSchema(contract);
        validateValue(contract, payload, contract instanceof Map<?, ?> m ? cast(m) : null, 0, "$");
    }

    /** Validates the schema structure and rejects unsupported keywords or dialects. */
    public static void validateSchema(Object schema) {
        Map<String, Object> root = schema instanceof Map<?, ?> m ? cast(m) : null;
        checkSchema(schema, "$", 0, new int[]{0}, root);
    }

    private static void rejectWildcards(Map<?, ?> entry, int index) {
        rejectWildcardValue(entry.get("model"), "model", index);
        if (entry.get("actions") instanceof List<?> actions)
            for (Object action : actions) rejectWildcardValue(action, "action", index);
        if (entry.get("fields") instanceof List<?> fields)
            for (Object field : fields) rejectWildcardValue(field, "field", index);
    }

    private static void rejectWildcardValue(Object value, String label, int index) {
        if (value instanceof String s && (s.contains("*") || s.contains("?")))
            throw new IllegalArgumentException(
                    "page grant wildcards are not allowed: entry #" + index + " " + label);
    }

    private static void validateGrantDomain(Object domain, int entryIndex) {
        if (domain == null) return;
        if (!(domain instanceof List<?> list))
            throw new IllegalArgumentException(
                    "page grant entry #" + entryIndex + " domain must be a domain array");
        validateDomainTokens(list, entryIndex, 0);
    }

    private static void validateDomainTokens(List<?> tokens, int entryIndex, int depth) {
        if (depth > 8)
            throw new IllegalArgumentException("page grant domain nesting is too deep");
        for (Object token : tokens) {
            if (token instanceof String op) {
                if (!List.of("&", "|", "!").contains(op))
                    throw new IllegalArgumentException("page grant entry #" + entryIndex
                            + " domain has invalid operator: " + op);
            } else if (token instanceof List<?> leaf) {
                if (leaf.size() != 3)
                    throw new IllegalArgumentException("page grant entry #" + entryIndex
                            + " domain leaf must have 3 elements");
                if (!(leaf.get(0) instanceof String field) || field.isBlank()
                        || field.contains("*") || field.contains("?"))
                    throw new IllegalArgumentException("page grant entry #" + entryIndex
                            + " domain field is invalid");
                if (!(leaf.get(1) instanceof String operator) || operator.isBlank()
                        || operator.contains("*") || operator.contains("?"))
                    throw new IllegalArgumentException("page grant entry #" + entryIndex
                            + " domain operator is invalid");
            } else {
                throw new IllegalArgumentException("page grant entry #" + entryIndex
                        + " domain token is invalid");
            }
        }
    }

    private static boolean typeAllowsObject(Object type) {
        if (type instanceof String s) return "object".equals(s);
        if (type instanceof List<?> list) return list.contains("object");
        return false;
    }

    private static Object parse(String json, String label) {
        if (json == null || json.isBlank())
            throw new IllegalArgumentException(label + " is required");
        try {
            return Json.parse(json);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(label + " is not valid JSON: " + e.getMessage());
        }
    }

    private static void checkSchema(Object schema, String path, int depth, int[] nodes,
                                    Map<String, Object> root) {
        if (depth > MAX_SCHEMA_DEPTH)
            throw new IllegalArgumentException("JSON Schema nesting is too deep at " + path);
        if (++nodes[0] > MAX_SCHEMA_NODES)
            throw new IllegalArgumentException("JSON Schema is too large");
        if (schema instanceof Boolean) return;
        if (!(schema instanceof Map<?, ?> raw))
            throw new IllegalArgumentException("JSON Schema at " + path + " must be an object or boolean");
        Map<String, Object> map = cast(raw);
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (ANNOTATIONS.contains(key)) {
                if ("$schema".equals(key) && !DIALECT.equals(value))
                    throw new IllegalArgumentException("unsupported JSON Schema dialect: " + value);
                continue;
            }
            if (!KEYWORDS.contains(key))
                throw new IllegalArgumentException("unsupported JSON Schema keyword: " + key);
            switch (key) {
                case "type" -> checkTypeKeyword(value, path);
                case "required" -> {
                    if (!(value instanceof List<?> list))
                        throw new IllegalArgumentException("required must be an array at " + path);
                    for (Object item : list)
                        if (!(item instanceof String s) || s.isBlank())
                            throw new IllegalArgumentException("required entries must be strings at " + path);
                }
                case "properties" -> {
                    if (!(value instanceof Map<?, ?> props))
                        throw new IllegalArgumentException("properties must be an object at " + path);
                    for (Map.Entry<?, ?> prop : props.entrySet()) {
                        if (String.valueOf(prop.getKey()).isBlank())
                            throw new IllegalArgumentException("property name is blank at " + path);
                        checkSchema(prop.getValue(), path + "/properties/" + prop.getKey(),
                                depth + 1, nodes, root);
                    }
                }
                case "additionalProperties" -> {
                    if (!(value instanceof Boolean))
                        checkSchema(value, path + "/additionalProperties", depth + 1, nodes, root);
                }
                case "items" -> checkSchema(value, path + "/items", depth + 1, nodes, root);
                case "enum" -> {
                    if (!(value instanceof List<?> list) || list.isEmpty())
                        throw new IllegalArgumentException("enum must be a non-empty array at " + path);
                }
                case "const" -> { /* any JSON value */ }
                case "minItems", "maxItems", "minLength", "maxLength" ->
                        checkNonNegativeInteger(key, value, path);
                case "minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum" ->
                        checkNumber(key, value, path);
                case "pattern" -> checkPattern(value, path);
                case "uniqueItems" -> {
                    if (!(value instanceof Boolean))
                        throw new IllegalArgumentException("uniqueItems must be a boolean at " + path);
                }
                case "allOf", "anyOf", "oneOf" -> {
                    if (!(value instanceof List<?> list) || list.isEmpty())
                        throw new IllegalArgumentException(key + " must be a non-empty array at " + path);
                    for (int i = 0; i < list.size(); i++)
                        checkSchema(list.get(i), path + "/" + key + "/" + i, depth + 1, nodes, root);
                }
                case "not" -> checkSchema(value, path + "/not", depth + 1, nodes, root);
                case "$defs" -> {
                    if (!(value instanceof Map<?, ?> defs))
                        throw new IllegalArgumentException("$defs must be an object at " + path);
                    for (Map.Entry<?, ?> def : defs.entrySet()) {
                        if (String.valueOf(def.getKey()).isBlank())
                            throw new IllegalArgumentException("$defs name is blank at " + path);
                        checkSchema(def.getValue(), path + "/$defs/" + def.getKey(),
                                depth + 1, nodes, root);
                    }
                }
                case "$ref" -> checkRef(value, path, root);
                default -> throw new IllegalArgumentException("unsupported JSON Schema keyword: " + key);
            }
        }
    }

    private static void checkTypeKeyword(Object value, String path) {
        if (value instanceof String s) {
            if (!TYPES.contains(s))
                throw new IllegalArgumentException("invalid JSON Schema type '" + s + "' at " + path);
            return;
        }
        if (!(value instanceof List<?> list) || list.isEmpty())
            throw new IllegalArgumentException("type must be a string or non-empty array at " + path);
        for (Object item : list)
            if (!(item instanceof String s) || !TYPES.contains(s))
                throw new IllegalArgumentException("invalid JSON Schema type '" + item + "' at " + path);
    }

    private static void checkNonNegativeInteger(String key, Object value, String path) {
        if (!(value instanceof Number n) || !isIntegral(n) || n.longValue() < 0)
            throw new IllegalArgumentException(key + " must be a non-negative integer at " + path);
    }

    private static void checkNumber(String key, Object value, String path) {
        if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue()))
            throw new IllegalArgumentException(key + " must be a number at " + path);
    }

    private static void checkPattern(Object value, String path) {
        if (!(value instanceof String pattern) || pattern.length() > MAX_PATTERN_LENGTH)
            throw new IllegalArgumentException("pattern must be a bounded string at " + path);
        try {
            Pattern.compile(pattern);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("invalid JSON Schema pattern at " + path + ": "
                    + e.getMessage());
        }
    }

    private static void checkRef(Object value, String path, Map<String, Object> root) {
        if (!(value instanceof String ref) || !ref.startsWith("#/$defs/"))
            throw new IllegalArgumentException("unsupported JSON Schema $ref at " + path
                    + ": only local #/$defs references are allowed");
        String name = ref.substring("#/$defs/".length());
        if (name.isBlank() || root == null || !(root.get("$defs") instanceof Map<?, ?> defs)
                || !defs.containsKey(name))
            throw new IllegalArgumentException("unresolved JSON Schema $ref at " + path + ": " + ref);
    }

    private static void validateValue(Object schema, Object value, Map<String, Object> root,
                                      int depth, String path) {
        if (depth > MAX_VALUE_DEPTH)
            throw new IllegalArgumentException("JSON Schema validation depth exceeded");
        if (schema instanceof Boolean b) {
            if (!b) throw mismatch(path, "value is not allowed");
            return;
        }
        if (!(schema instanceof Map<?, ?> raw))
            throw new IllegalArgumentException("invalid JSON Schema at " + path);
        Map<String, Object> map = cast(raw);
        if (map.get("$ref") instanceof String ref) {
            Object target = resolveRef(ref, root);
            validateValue(target, value, root, depth + 1, path);
        }
        Object typeSpec = map.get("type");
        if (typeSpec != null && !matchesType(typeSpec, value))
            throw mismatch(path, "expected type " + typeSpec);
        if (map.containsKey("const") && !deepEquals(value, map.get("const")))
            throw mismatch(path, "const value mismatch");
        if (map.get("enum") instanceof List<?> enums) {
            boolean matched = false;
            for (Object candidate : enums)
                if (deepEquals(value, candidate)) { matched = true; break; }
            if (!matched) throw mismatch(path, "enum value mismatch");
        }
        if (value instanceof String str) validateString(map, str, path);
        else if (value instanceof Number num) validateNumber(map, num, path);
        else if (value instanceof List<?> list) validateArray(map, list, root, depth, path);
        else if (value instanceof Map<?, ?> obj) validateObject(map, obj, root, depth, path);
        if (map.get("allOf") instanceof List<?> allOf)
            for (Object sub : allOf) validateValue(sub, value, root, depth + 1, path);
        if (map.get("anyOf") instanceof List<?> anyOf) {
            boolean matched = false;
            for (Object sub : anyOf)
                if (passes(sub, value, root, depth + 1, path)) { matched = true; break; }
            if (!matched) throw mismatch(path, "anyOf value mismatch");
        }
        if (map.get("oneOf") instanceof List<?> oneOf) {
            int count = 0;
            for (Object sub : oneOf)
                if (passes(sub, value, root, depth + 1, path)) count++;
            if (count != 1) throw mismatch(path, "oneOf value mismatch");
        }
        if (map.containsKey("not") && passes(map.get("not"), value, root, depth + 1, path))
            throw mismatch(path, "not value mismatch");
    }

    private static void validateString(Map<String, Object> schema, String value, String path) {
        int length = value.codePointCount(0, value.length());
        if (schema.get("minLength") instanceof Number n && length < n.intValue())
            throw mismatch(path, "string is shorter than minLength");
        if (schema.get("maxLength") instanceof Number n && length > n.intValue())
            throw mismatch(path, "string is longer than maxLength");
        if (schema.get("pattern") instanceof String pattern && !Pattern.compile(pattern).matcher(value).find())
            throw mismatch(path, "string does not match pattern");
    }

    private static void validateNumber(Map<String, Object> schema, Number value, String path) {
        double number = value.doubleValue();
        if (schema.get("minimum") instanceof Number n && number < n.doubleValue())
            throw mismatch(path, "number is less than minimum");
        if (schema.get("maximum") instanceof Number n && number > n.doubleValue())
            throw mismatch(path, "number is greater than maximum");
        if (schema.get("exclusiveMinimum") instanceof Number n && number <= n.doubleValue())
            throw mismatch(path, "number is not greater than exclusiveMinimum");
        if (schema.get("exclusiveMaximum") instanceof Number n && number >= n.doubleValue())
            throw mismatch(path, "number is not less than exclusiveMaximum");
    }

    private static void validateArray(Map<String, Object> schema, List<?> value,
                                      Map<String, Object> root, int depth, String path) {
        if (schema.get("minItems") instanceof Number n && value.size() < n.intValue())
            throw mismatch(path, "array has fewer items than minItems");
        if (schema.get("maxItems") instanceof Number n && value.size() > n.intValue())
            throw mismatch(path, "array has more items than maxItems");
        if (Boolean.TRUE.equals(schema.get("uniqueItems"))) {
            for (int i = 0; i < value.size(); i++)
                for (int j = i + 1; j < value.size(); j++)
                    if (deepEquals(value.get(i), value.get(j)))
                        throw mismatch(path, "array items are not unique");
        }
        if (schema.get("items") != null)
            for (int i = 0; i < value.size(); i++)
                validateValue(schema.get("items"), value.get(i), root, depth + 1,
                        path + "[" + i + "]");
    }

    private static void validateObject(Map<String, Object> schema, Map<?, ?> value,
                                       Map<String, Object> root, int depth, String path) {
        if (schema.get("required") instanceof List<?> required) {
            for (Object item : required)
                if (item instanceof String name && !value.containsKey(name))
                    throw mismatch(path, "missing required property " + name);
        }
        Map<?, ?> properties = schema.get("properties") instanceof Map<?, ?> p ? p : Map.of();
        for (Map.Entry<?, ?> entry : value.entrySet()) {
            String key = String.valueOf(entry.getKey());
            String childPath = path + "/" + key;
            if (properties.containsKey(key)) {
                validateValue(properties.get(key), entry.getValue(), root, depth + 1, childPath);
            } else if (schema.containsKey("additionalProperties")) {
                Object additional = schema.get("additionalProperties");
                if (Boolean.FALSE.equals(additional))
                    throw mismatch(path, "additional property is not allowed: " + key);
                if (!(additional instanceof Boolean))
                    validateValue(additional, entry.getValue(), root, depth + 1, childPath);
            }
        }
    }

    private static boolean passes(Object schema, Object value, Map<String, Object> root,
                                  int depth, String path) {
        try {
            validateValue(schema, value, root, depth, path);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static Object resolveRef(String ref, Map<String, Object> root) {
        if (!ref.startsWith("#/$defs/") || root == null
                || !(root.get("$defs") instanceof Map<?, ?> defs))
            throw new IllegalArgumentException("unresolved JSON Schema $ref: " + ref);
        String name = ref.substring("#/$defs/".length());
        if (!defs.containsKey(name))
            throw new IllegalArgumentException("unresolved JSON Schema $ref: " + ref);
        return defs.get(name);
    }

    private static boolean matchesType(Object typeSpec, Object value) {
        if (typeSpec instanceof String s) return matchesSingleType(s, value);
        if (typeSpec instanceof List<?> list) {
            for (Object item : list)
                if (item instanceof String s && matchesSingleType(s, value)) return true;
        }
        return false;
    }

    private static boolean matchesSingleType(String type, Object value) {
        return switch (type) {
            case "object" -> value instanceof Map<?, ?>;
            case "array" -> value instanceof List<?>;
            case "string" -> value instanceof String;
            case "number" -> value instanceof Number n && Double.isFinite(n.doubleValue());
            case "integer" -> value instanceof Number n && isIntegral(n);
            case "boolean" -> value instanceof Boolean;
            case "null" -> value == null;
            default -> false;
        };
    }

    private static boolean isIntegral(Number number) {
        if (number instanceof Long || number instanceof Integer || number instanceof Short
                || number instanceof Byte) return true;
        double value = number.doubleValue();
        return Double.isFinite(value) && value == Math.rint(value);
    }

    private static boolean deepEquals(Object left, Object right) {
        if (left instanceof Number a && right instanceof Number b)
            return Double.compare(a.doubleValue(), b.doubleValue()) == 0;
        if (left instanceof List<?> a && right instanceof List<?> b) {
            if (a.size() != b.size()) return false;
            for (int i = 0; i < a.size(); i++)
                if (!deepEquals(a.get(i), b.get(i))) return false;
            return true;
        }
        if (left instanceof Map<?, ?> a && right instanceof Map<?, ?> b) {
            if (a.size() != b.size()) return false;
            for (Map.Entry<?, ?> entry : a.entrySet()) {
                if (!b.containsKey(entry.getKey())) return false;
                if (!deepEquals(entry.getValue(), b.get(entry.getKey()))) return false;
            }
            return true;
        }
        return Objects.equals(left, right);
    }

    private static IllegalArgumentException mismatch(String path, String detail) {
        return new IllegalArgumentException("value does not match JSON Schema at " + path
                + ": " + detail);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Object value) {
        return (Map<String, Object>) value;
    }
}
