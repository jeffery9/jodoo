package jodoo.core.bdd;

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
}
