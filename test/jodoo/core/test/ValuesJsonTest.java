package jodoo.core.test;

import jodoo.core.orm.Env;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.store.Json;
import jodoo.core.expr.Values;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Field value coercion, dot-path traversal and the JDK-only JSON codec. */
public class ValuesJsonTest {

    @Test("idsOf extracts integers from scalars and collections")
    public void idsOf() {
        eq(Values.idsOf(3), List.of(3));
        eq(Values.idsOf(3L), List.of(3));
        eq(Values.idsOf(List.of(1, 2L, "x", 4)), List.of(1, 2, 4));
        eq(Values.idsOf(null), List.of());
    }

    @Test("num and bool follow Odoo-like loose conversions")
    public void numAndBool() {
        numEq(Values.num(7), 7);
        numEq(Values.num(2.5), 2.5);
        numEq(Values.num(true), 1);
        numEq(Values.num(false), 0);
        numEq(Values.num("12.5"), 12.5);
        numEq(Values.num(""), 0);
        numEq(Values.num("abc"), 0);
        numEq(Values.num(null), 0);
        isTrue(Values.bool(true));
        isTrue(Values.bool(1));
        isTrue(Values.bool("x"));
        isFalse(Values.bool(false));
        isFalse(Values.bool(0.0));
        isFalse(Values.bool(""));
        isFalse(Values.bool(null));
    }

    @Test("coerce normalizes each field type and respects null")
    public void coerce() {
        eq(Values.coerce(FieldDef.of("i", FieldType.INTEGER).build(), 3.9), 3);
        eq(Values.coerce(FieldDef.of("f", FieldType.FLOAT).build(), 3), 3.0);
        eq(Values.coerce(FieldDef.of("b", FieldType.BOOLEAN).build(), "yes"), true);
        eq(Values.coerce(FieldDef.of("c", FieldType.CHAR).build(), 42), "42");
        eq(Values.coerce(FieldDef.of("s", FieldType.SELECTION).build(), 7), "7");
        eq(Values.coerce(FieldDef.of("p", FieldType.MANY2ONE).build(), List.of(9, 10)), 9);
        eq(Values.coerce(FieldDef.of("o", FieldType.ONE2MANY).build(), List.of(1, 2)), List.of(1, 2));
        eq(Values.coerce(FieldDef.of("m", FieldType.MANY2MANY).build(), 4), List.of(4));
        isNull(Values.coerce(FieldDef.of("c", FieldType.CHAR).build(), null));
    }

    @Test("compatible rejects wrong Java types for each field type")
    public void compatible() {
        isTrue(Values.compatible(FieldType.INTEGER, 1));
        isFalse(Values.compatible(FieldType.INTEGER, "1"));
        isTrue(Values.compatible(FieldType.FLOAT, 1.5));
        isFalse(Values.compatible(FieldType.BOOLEAN, 1));
        isTrue(Values.compatible(FieldType.BOOLEAN, false));
        isTrue(Values.compatible(FieldType.CHAR, "x"));
        isFalse(Values.compatible(FieldType.CHAR, 1));
        isTrue(Values.compatible(FieldType.SELECTION, "draft"));
        isTrue(Values.compatible(FieldType.MANY2ONE, 1));
        isTrue(Values.compatible(FieldType.MANY2ONE, List.of(1)));
        isTrue(Values.compatible(FieldType.ONE2MANY, List.of(1)));
        isTrue(Values.compatible(FieldType.MANY2MANY, 1));
        isTrue(Values.compatible(FieldType.DATE, "2026-12-23"));
        isTrue(Values.compatible(FieldType.CHAR, null));
    }

    @Test("path traverses relations and returns all matched leaf values")
    public void path() throws Exception {
        Fixtures.Runtime rt = Fixtures.base();
        Env env = rt.env();
        int acme = Fixtures.partner(env, "Acme");
        int order = Fixtures.order(env, "SO-1", acme);
        eq(Values.path(env, "sale.order", order, "name"), List.of("SO-1"));
        eq(Values.path(env, "sale.order", order, "partner_id.name"), List.of("Acme"));
        eq(Values.scalar(env, "sale.order", order, "partner_id.name"), "Acme");
        eq(Values.path(env, "sale.order", order, "ghost"), List.of());
        eq(Values.path(env, "ghost.model", order, "name"), List.of());
        eq(Values.path(env, "sale.order", order, "partner_id.ghost"), List.of());
        eq(Values.path(env, "res.partner", acme, "name"), List.of("Acme"));
    }

    @Test("JSON parse handles all primitives, nesting and escapes")
    public void jsonParse() {
        Map<String, Object> doc = Json.object("{\"a\":1,\"b\":2.5,\"c\":true,\"d\":false,"
                + "\"e\":null,\"f\":[\"x\",[1,2]],\"g\":\"line\\n\\t\\\"\\\\\\/\\u0041\"}");
        eq(doc.get("a"), 1);
        eq(doc.get("b"), 2.5);
        eq(doc.get("c"), true);
        eq(doc.get("d"), false);
        isNull(doc.get("e"));
        eq(((List<?>) doc.get("f")).size(), 2);
        eq(doc.get("g"), "line\n\t\"\\/A");
        eq(Json.parse("{}"), Map.of());
        eq(Json.parse("[]"), List.of());
        eq(Json.parse("-42"), -42);
        eq(Json.parse("2147483648"), 2147483648L);
    }

    @Test("JSON stringify escapes control chars and roundtrips nested documents")
    public void jsonStringify() {
        Map<String, Object> doc = Map.of("a", 1, "b", List.of("x", "y"), "c", true,
                "d", "tab\there\n\"quoted\"\\slash\u0007");
        String s = Json.stringify(doc);
        eq(Json.stringify(Json.parse(s)), s);
        isTrue(s.contains("\\u0007"));
        isTrue(s.contains("\\t"));
        isTrue(s.contains("\\\""));
        eq(Json.stringify(null), "null");
        eq(Json.stringify(List.of(1, "two", false)), "[1,\"two\",false]");
    }

    @Test("JSON parser rejects malformed input")
    public void jsonErrors() {
        throwsOf(IllegalArgumentException.class, () -> Json.parse("{} {}"));
        throwsOf(IllegalArgumentException.class, () -> Json.parse("\"unterminated"));
        throwsOf(IllegalArgumentException.class, () -> Json.parse("\"bad\\q\""));
        throwsOf(IllegalArgumentException.class, () -> Json.parse("{1:2}"));
        throwsOf(IllegalArgumentException.class, () -> Json.parse("{\"a\" 2}"));
        throwsOf(IllegalArgumentException.class, () -> Json.parse("tru"));
        throwsOf(IllegalArgumentException.class, () -> Json.parse("["));
        throwsOf(IllegalArgumentException.class, () -> Json.parse("xyz"));
    }

    @Test("JSON parse and stringify bound container nesting to prevent stack exhaustion")
    public void jsonDepthLimit() {
        String ok = "[".repeat(64) + "]".repeat(64);
        eq(Json.parse(ok), Json.parse(Json.stringify(Json.parse(ok))));
        throwsOf(IllegalArgumentException.class,
                () -> Json.parse("[".repeat(65) + "]".repeat(65)));
        throwsOf(IllegalArgumentException.class,
                () -> Json.parse("{\"a\":".repeat(65) + "1" + "}".repeat(65)));
        Object[] deep = new Object[1];
        deep[0] = "1";
        for (int i = 0; i < 65; i++) deep[0] = java.util.List.of(deep[0]);
        Object tooDeep = deep[0];
        throwsOf(IllegalArgumentException.class, () -> Json.stringify(tooDeep));
        throwsOf(IllegalArgumentException.class, () -> Json.parse(null));
    }

    @Test("Hostile JSON input fails closed with bounded errors and never emits invalid JSON")
    public void jsonHostileInputFailsClosed() {
        for (String hostile : List.of("\"abc\\", "[\"\\u12\"]", "{\"a\":\"\\uZZZZ\"}",
                "[\"\\u\"]", "[\"raw\u0001control\"]", "[1e999]", "[-1e999]",
                "{\"a\":1e999}", "{\"a\":NaN}", "[]", "42", "null")) {
            if (hostile.equals("[]") || hostile.equals("42") || hostile.equals("null")) {
                Throwable t = throwsOf(IllegalArgumentException.class, () -> Json.object(hostile));
                isTrue(String.valueOf(t.getMessage()).contains("JSON root"), hostile);
            } else {
                Throwable t = throwsOf(IllegalArgumentException.class, () -> Json.parse(hostile));
                String message = String.valueOf(t.getMessage());
                isFalse(message.contains("String index out of range")
                        || message.contains("under radix 16")
                        || message.contains("For input string"), hostile + ": " + message);
            }
        }
        throwsOf(IllegalArgumentException.class, () -> Json.object("null"));
        throwsOf(IllegalArgumentException.class,
                () -> Json.stringify(Double.POSITIVE_INFINITY));
        throwsOf(IllegalArgumentException.class,
                () -> Json.stringify(Map.of("x", Double.NaN)));
        eq(Json.stringify(Json.parse("\"\\u0041\"")), "\"A\"");
        eq(Json.stringify(Json.parse("[1e-999]")), "[0.0]");
    }
}
