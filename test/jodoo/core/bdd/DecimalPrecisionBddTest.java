package jodoo.core.bdd;

import jodoo.core.expr.DecimalMath;
import jodoo.core.expr.Expr;
import jodoo.core.http.RegistryPresets;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.PrecisionService;
import jodoo.core.res.DecimalPrecisionDefs;
import jodoo.core.res.ResDefs;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios for R14 decimal.precision and rounded numeric fields. */
public class DecimalPrecisionBddTest {
    private static Fixtures.Runtime precision() {
        List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
        defs.add(ModelDef.define("test", "dp.order")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("currency_id", FieldType.MANY2ONE)
                        .comodel(ResDefs.RES_CURRENCY).build())
                .field(FieldDef.of("price", FieldType.FLOAT).digits(2).build())
                .field(FieldDef.of("unit_cost", FieldType.FLOAT)
                        .precision("Product Unit of Measure").build())
                .field(FieldDef.of("amount", FieldType.MONETARY)
                        .currencyField("currency_id").build())
                .field(FieldDef.of("total", FieldType.MONETARY)
                        .currencyField("currency_id")
                        .compute("amount + price", "amount", "price").store(false).build())
                .build());
        RegistryManager mgr = RegistryPresets.withResModels(defs);
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        return new Fixtures.Runtime(mgr, store, new Env(mgr.current(), store));
    }

    private static int precisionRow(Env env, String name, int digits) throws Exception {
        return env.create(DecimalPrecisionDefs.MODEL, Map.of("name", name, "digits", digits));
    }

    @Test("Given named decimal precision lookup; then rows override defaults, unknown names and invalid digits fail without changing generation")
    public void namedPrecisionLookupFallbackAndValidation() throws Exception {
        Fixtures.Runtime r = precision();
        Env env = r.env();
        eq(PrecisionService.getPrecision(env, "Account"), 2);
        eq(PrecisionService.getPrecision(env, "Product Unit of Measure"), 3);

        int row = precisionRow(env, "Account", 4);
        eq(PrecisionService.getPrecision(env, "Account"), 4);
        env.write(DecimalPrecisionDefs.MODEL, List.of(row), Map.of("digits", 5));
        eq(PrecisionService.getPrecision(env, "Account"), 5);

        long generation = r.mgr().generation();
        Throwable unknown = throwsOf(IllegalArgumentException.class,
                () -> PrecisionService.getPrecision(env, "No Such Precision"));
        isTrue(unknown.getMessage().contains("unknown decimal precision"));
        Throwable invalid = throwsOf(IllegalArgumentException.class,
                () -> precisionRow(env, "Broken", 25));
        isTrue(invalid.getMessage().contains("digits out of range"));
        eq(r.mgr().generation(), generation);

        Throwable badDigits = throwsOf(IllegalArgumentException.class,
                () -> FieldDef.of("p", FieldType.FLOAT).digits(19));
        isTrue(badDigits.getMessage().contains("digits out of range"));
        throwsOf(IllegalArgumentException.class,
                () -> FieldDef.of("name", FieldType.CHAR).digits(2).build());
        throwsOf(IllegalArgumentException.class,
                () -> FieldDef.of("price", FieldType.FLOAT).currencyField("currency_id").build());
        FieldDef tuple = FieldDef.fromMap(Map.of("name", "price", "type", "float", "digits", List.of(16, 3)));
        eq(tuple.digits, 3);
        FieldDef named = FieldDef.fromMap(Map.of("name", "price", "type", "float", "digits", "Account"));
        eq(named.precision, "Account");
    }

    @Test("Given rounded numeric fields; when I create, write and compute and then change precision; then values are rounded half-up without retroactive rewrite")
    public void halfUpRoundingOnCreateWriteAndCompute() throws Exception {
        Fixtures.Runtime r = precision();
        Env env = r.env();
        int id = env.create("dp.order", Map.of("price", 1.235, "unit_cost", 1.2345));
        numEq(env.read("dp.order", id, "price"), 1.24);
        numEq(env.read("dp.order", id, "unit_cost"), 1.235);
        env.write("dp.order", List.of(id), Map.of("price", -1.235, "unit_cost", 1.2345));
        numEq(env.read("dp.order", id, "price"), -1.24);
        numEq(env.read("dp.order", id, "unit_cost"), 1.235);

        int row = precisionRow(env, "Product Unit of Measure", 4);
        numEq(env.read("dp.order", id, "unit_cost"), 1.235);
        env.write("dp.order", List.of(id), Map.of("unit_cost", 1.2345));
        numEq(env.read("dp.order", id, "unit_cost"), 1.2345);
        env.write(DecimalPrecisionDefs.MODEL, List.of(row), Map.of("digits", 4));
        numEq(env.read("dp.order", id, "unit_cost"), 1.2345);
    }

    @Test("Given monetary fields with currency_id; when I write with different currency decimal_places; then values round against currency precision")
    public void monetaryDigitsResolveAgainstCurrency() throws Exception {
        Fixtures.Runtime r = precision();
        Env env = r.env();
        int usd = env.create(ResDefs.RES_CURRENCY,
                Map.of("name", "USD", "symbol", "$", "decimal_places", 3));
        int jpy = env.create(ResDefs.RES_CURRENCY,
                Map.of("name", "JPY", "symbol", "Y", "decimal_places", 0));
        int a = env.create("dp.order", Map.of("currency_id", usd, "amount", 1.2345, "price", 1.00));
        int b = env.create("dp.order", Map.of("currency_id", jpy, "amount", 1.5, "price", 0.0));
        numEq(env.read("dp.order", a, "amount"), 1.235);
        numEq(env.read("dp.order", a, "total"), 2.235);
        numEq(env.read("dp.order", b, "amount"), 2.0);
        numEq(env.read("dp.order", b, "total"), 2.0);

        env.write(ResDefs.RES_CURRENCY, List.of(usd), Map.of("decimal_places", 2));
        int c = env.create("dp.order", Map.of("currency_id", usd, "amount", 1.235));
        numEq(env.read("dp.order", c, "amount"), 1.24);
        numEq(env.read("dp.order", a, "amount"), 1.235);
    }

    @Test("Given the exact decimal wrapper; when I add, compare, round and format decimal values; then results stay exact with HALF_UP and expressions use the same arithmetic")
    public void exactDecimalWrapperAndExpressionArithmetic() {
        Fixtures.Runtime r = precision();
        Env env = r.env();
        numEq(DecimalMath.add(0.1, 0.2), 0.3);
        isTrue(DecimalMath.equals(DecimalMath.add(0.1, 0.2), 0.3),
                "0.1 + 0.2 must equal 0.3 in exact decimal arithmetic");
        numEq(DecimalMath.subtract(1.0, 0.9), 0.1);
        numEq(DecimalMath.multiply(1.1, 3.0), 3.3);
        numEq(DecimalMath.divide(1.0, 3.0, 2), 0.33);
        numEq(DecimalMath.round(1.005, 2), 1.01);
        numEq(DecimalMath.round(-1.5, 0), -2.0);
        numEq(DecimalMath.roundTo(1.255, 0.01), 1.26);
        eq(DecimalMath.format(1.005, 2), "1.01");
        eq(DecimalMath.format(-1.5, 0), "-2");
        isTrue(DecimalMath.compare(0.1, 0.1) == 0);
        throwsOf(IllegalArgumentException.class, () -> DecimalMath.of("abc"));
        numEq(Expr.parse("0.1 + 0.2").eval(env, "dp.order", 0), 0.3);
        eq(Expr.parse("0.1 + 0.2 == 0.3").eval(env, "dp.order", 0), Boolean.TRUE);
        eq(Expr.parse("'abc' < 10").eval(env, "dp.order", 0), Boolean.TRUE);
    }

    @Test("Given the client exact decimal wrapper; when I inspect its load order and expression, domain and formatter call sites; then decimal.js loads before expr.js and all numeric operations delegate to BigInt HALF_UP decimals")
    public void clientExactDecimalWiring() throws Exception {
        String decimal = java.nio.file.Files.readString(java.nio.file.Path.of(
                "addons/web/static/sdk/decimal.js"));
        for (String token : List.of("typeof value.coeff === \"bigint\"", "function halveUp",
                "MAX_SCALE", "DECIMAL_RE", "const Decimal = {", "sdk.Decimal = Decimal", "format: format"))
            isTrue(decimal.contains(token), "missing decimal wrapper capability: " + token);
        isTrue(decimal.contains("halveUp") && decimal.contains("10n ** BigInt(drop)"),
                "decimal quantize must use exact BigInt HALF_UP");
        for (String path : List.of("addons/web/data/assets.xml", "addons/web/manifest.toml",
                "test/js/helpers.js", "test/js/dom-harness.js")) {
            String source = java.nio.file.Files.readString(java.nio.file.Path.of(path));
            isTrue(source.indexOf("decimal") > 0 && source.indexOf("decimal") < source.indexOf("expr"),
                    path + " must load decimal.js before expr.js");
        }
        isTrue(java.nio.file.Files.readString(java.nio.file.Path.of("addons/web/static/index.html"))
                        .contains("<script type=\"module\" src=\"/web/sdk/index.js\"></script>"),
                "index.html must load the native ES module SDK entry");
        String expr = java.nio.file.Files.readString(java.nio.file.Path.of(
                "addons/web/static/sdk/expr.js"));
        for (String token : List.of("sdk.Decimal.equals(left, right)", "sdk.Decimal.round(v, Number(d || 0))",
                "sdk.Decimal[opName](a, b)", "function compareOp(op, left, right)",
                "sdk.Decimal.compare(left, right)"))
            isTrue(expr.contains(token), "expression must delegate to exact decimals: " + token);
        isFalse(expr.contains("Math.round"), "expr.js must not retain a raw Math.round fallback");
        String domain = java.nio.file.Files.readString(java.nio.file.Path.of(
                "addons/web/static/sdk/domain.js"));
        isTrue(domain.contains("sdk.Decimal.compare(value, expected)"),
                "domain comparisons must delegate to exact decimals");
        String widgets = java.nio.file.Files.readString(java.nio.file.Path.of(
                "addons/web/static/runtime/widgets.js"));
        isTrue(widgets.contains("dec.format(value, d)")
                        && widgets.contains("dec.multiply(v, 100)")
                        && widgets.contains("dec.multiply(v, 60)"),
                "display formatters must delegate to exact decimals");
        isFalse(widgets.contains("num(value).toFixed"),
                "display formatters must not fall back to binary float toFixed");
        String suite = java.nio.file.Files.readString(java.nio.file.Path.of("test/js/decimal.test.js"));
        for (String token : List.of("sdk.Decimal provides exact HALF_UP",
                "Expression and domain evaluation use exact decimal",
                "formatters use exact HALF_UP"))
            isTrue(suite.contains(token), "executable decimal suite missing: " + token);
    }
}
