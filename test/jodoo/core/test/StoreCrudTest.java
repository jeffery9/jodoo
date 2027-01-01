package jodoo.core.test;

import jodoo.core.orm.Env;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Generic record store, CRUD semantics, validation and query methods. */
public class StoreCrudTest {
    private Fixtures.Runtime rt;
    private Env env;

    @Before
    public void setup() throws Exception {
        rt = Fixtures.base();
        env = rt.env();
    }

    @Test("MemoryStore isolates rows by model and returns immutable shared snapshots")
    public void memoryStore() {
        Store s = new MemoryStore();
        eq(s.ids("m"), List.of());
        isNull(s.get("m", 1));
        eq(s.nextId("m"), 1);
        eq(s.nextId("m"), 2);
        eq(s.nextId("other"), 1);
        Map<String, Object> row = Map.of("name", "A");
        s.put("m", 10, row);
        Map<String, Object> fetched = s.get("m", 10);
        throwsOf(UnsupportedOperationException.class, () -> fetched.put("name", "MUTATED"));
        eq(s.get("m", 10).get("name"), "A");
        eq(s.nextId("m"), 11);
        eq(s.ids("m"), List.of(10));
        s.delete("m", 10);
        isNull(s.get("m", 10));
        eq(s.ids("m"), List.of());
    }

    @Test("FileStore serves batched and field reads from one snapshot and sees external replacements")
    public void fileStoreSnapshots() throws Exception {
        Path dir = Files.createTempDirectory("jodoo-file-store");
        try {
            jodoo.host.FileStore s = new jodoo.host.FileStore(dir);
            s.put("m", 1, Map.of("name", "A", "v", 1));
            s.put("m", 2, Map.of("name", "B", "v", 2));
            eq(s.getField("m", 1, "name"), "A");
            eq(s.ids("m"), List.of(1, 2));
            isNull(s.getAll("m", List.of(3)).get(3));
            eq(s.getAllOfModel("m").size(), 2);
            Path data = dir.resolve("m.json");
            Path tmp = dir.resolve("m.json.tmp");
            Files.writeString(tmp, "{\"3\":{\"name\":\"C\"},\"_seq\":3}");
            Files.setLastModifiedTime(tmp, FileTime.fromMillis(System.currentTimeMillis() + 5000));
            Files.move(tmp, data, StandardCopyOption.REPLACE_EXISTING);
            eq(s.getField("m", 3, "name"), "C");
            isNull(s.getField("m", 1, "name"));
            eq(s.ids("m"), List.of(3));
        } finally {
            try (java.util.stream.Stream<Path> files = Files.list(dir)) {
                for (Path f : files.toList()) Files.deleteIfExists(f);
            }
            Files.deleteIfExists(dir);
        }
    }

    @Test("create applies defaults, coerces values and ignores id / computed writes")
    public void createDefaultsAndCoercion() throws Exception {
        int p = env.create("res.partner", Map.of("name", "Acme", "id", 999));
        eq(p, 1);
        eq(env.read("res.partner", p, "active"), Boolean.TRUE);
        eq(env.read("res.partner", p, "vip"), Boolean.FALSE);
        isNull(env.read("res.partner", p, "email"));
        int line = env.create("sale.order.line", Map.of("qty", 3.7, "price", 2, "subtotal", 999.0));
        eq(env.read("sale.order.line", line, "qty"), 3);
        eq(env.read("sale.order.line", line, "subtotal"), 6.0);
    }

    @Test("create enforces required fields, selection values, types and relation existence")
    public void createValidation() {
        throwsOf(IllegalArgumentException.class, () -> env.create("res.partner", Map.of()));
        throwsOf(IllegalArgumentException.class, () -> env.create("sale.order",
                Map.of("name", "SO", "state", "unknown")));
        throwsOf(IllegalArgumentException.class, () -> env.create("sale.order.line",
                Map.of("qty", "3")));
        throwsOf(IllegalArgumentException.class, () -> env.create("sale.order",
                Map.of("partner_id", 999)));
        throwsOf(IllegalArgumentException.class, () -> env.create("ghost", Map.of()));
        throwsOf(IllegalArgumentException.class, () -> env.create("res.partner",
                Map.of("name", "A", "ghost", 1)));
    }

    @Test("read resolves computed fields, proxy fields and inverse one2many")
    public void readVariants() throws Exception {
        int p = Fixtures.partner(env, "Acme");
        int u = env.create("res.users", Map.of("login", "admin", "partner_id", p));
        eq(env.read("res.users", u, "name"), "Acme");
        eq(env.read("res.users", u, "active"), Boolean.TRUE);
        isNull(env.read("res.users", u, "ghost"));
        isNull(env.read("ghost", u, "name"));
        int o = Fixtures.order(env, "SO-1", p);
        eq(env.read("sale.order", o, "order_line_ids"), List.of());
        int l = env.create("sale.order.line", Map.of("order_id", o, "qty", 2, "price", 4.0));
        eq(env.read("sale.order", o, "order_line_ids"), List.of(l));
        eq(env.read("sale.order", o, "amount_total"), 8.0);
        eq(env.readRaw("sale.order", o, "amount_total"), 8.0);
        eq(env.readRaw("sale.order", o, "amount_total"), 8.0);
    }

    @Test("write updates multiple records, ignores computed writes and rejects required null")
    public void writeSemantics() throws Exception {
        int p1 = Fixtures.partner(env, "A");
        int p2 = Fixtures.partner(env, "B");
        env.write("res.partner", List.of(p1, p2), Map.of("vip", true, "id", 999));
        eq(env.read("res.partner", p1, "vip"), Boolean.TRUE);
        eq(env.read("res.partner", p2, "vip"), Boolean.TRUE);
        eq(env.read("res.partner", p1, "id"), p1);
        env.write("res.partner", List.of(p1), Map.of("name", "A2"));
        eq(env.read("res.partner", p1, "name"), "A2");
        eq(env.read("res.partner", p2, "name"), "B");
        throwsOf(IllegalArgumentException.class,
                () -> env.write("res.partner", List.of(p1),
                        java.util.Collections.singletonMap("name", null)));
        int o = Fixtures.order(env, "SO-1", p1);
        env.write("sale.order", List.of(o), Map.of("amount_total", 999.0));
        isNull(env.read("sale.order", o, "amount_total"));
        throwsOf(IllegalArgumentException.class,
                () -> env.write("ghost", List.of(1), Map.of("name", "x")));
        throwsOf(IllegalArgumentException.class,
                () -> env.write("res.partner", List.of(p1), Map.of("ghost", 1)));
    }

    @Test("unlink removes records and search/read reflect deletion")
    public void unlink() throws Exception {
        int p1 = Fixtures.partner(env, "A");
        int p2 = Fixtures.partner(env, "B");
        env.unlink("res.partner", List.of(p1));
        isNull(env.read("res.partner", p1, "name"));
        eq(env.search("res.partner", List.of()), List.of(p2));
        throwsOf(IllegalArgumentException.class, () -> env.unlink("ghost", List.of(1)));
    }

    @Test("search and searchRead support domains, projection and default field set")
    public void searchRead() throws Exception {
        int p1 = Fixtures.partner(env, "Acme");
        int p2 = Fixtures.partner(env, "Beta");
        int o1 = Fixtures.order(env, "SO-1", p1);
        int o2 = Fixtures.order(env, "SO-2", p2);
        eq(env.search("sale.order", List.of(List.of("name", "ilike", "so-"))), List.of(o1, o2));
        eq(env.search("sale.order", List.of(List.of("partner_id.name", "=", "Acme"))), List.of(o1));
        List<Map<String, Object>> rows = env.searchRead("sale.order",
                List.of(List.of("name", "=", "SO-1")), List.of("name", "state"));
        eq(rows.size(), 1);
        eq(rows.get(0), Map.of("id", o1, "name", "SO-1", "state", "draft"));
        List<Map<String, Object>> all = env.searchRead("res.partner", List.of(), null);
        eq(all.size(), 2);
        isTrue(all.get(0).containsKey("active"));
    }

    @Test("invoke dispatches layered methods and rejects unknown methods")
    public void methodDispatch() throws Exception {
        int p = Fixtures.partner(env, "Acme");
        int o = Fixtures.order(env, "SO-1", p);
        eq(env.invoke("sale.order", List.of(o), "action_confirm"), "confirmed+");
        eq(env.read("sale.order", o, "state"), "confirmed");
        throwsOf(IllegalArgumentException.class,
                () -> env.invoke("sale.order", List.of(o), "no_such_method"));
        throwsOf(IllegalArgumentException.class,
                () -> env.invoke("ghost", List.of(o), "action_confirm"));
    }

    @Test("store is pluggable: alternate Store implementation works with Env")
    public void customStore() throws Exception {
        RegistryManager mgr = new RegistryManager(Fixtures.tinyModels());
        Store custom = new MemoryStore();
        Env e = new Env(mgr.current(), custom, 42);
        eq(e.uid, 42);
        int id = e.create("t.item", Map.of("name", "X", "qty", 2));
        eq(e.read("t.item", id, "total"), 2.0);
        eq(custom.get("t.item", id).get("double_total"), 4.0);
    }

    @Test("MemoryStore.get returns a stable read-only row view and getField reads directly")
    public void immutableRowsAndGetField() {
        Store store = new MemoryStore();
        store.put("res.partner", 1, Map.of("name", "Acme", "active", true));
        Map<String, Object> first = store.get("res.partner", 1);
        Map<String, Object> second = store.get("res.partner", 1);
        isTrue("get returns a shared read-only view", first == second);
        throwsOf(UnsupportedOperationException.class, () -> first.put("name", "Other"));
        eq(store.getField("res.partner", 1, "name"), "Acme");
        eq(store.getField("res.partner", 1, "missing"), null);
        eq(store.getField("res.partner", 99, "name"), null);
        store.put("res.partner", 1, Map.of("name", "Beta"));
        eq(store.getField("res.partner", 1, "name"), "Beta");
        eq(first.get("name"), "Acme");
    }

    @Test("Env rollback restores stable immutable rows across chained writes")
    public void undoWithImmutableRows() throws Exception {
        int id = env.create("res.partner", Map.of("name", "Acme"));
        Map<String, Object> original = env.store.get("res.partner", id);
        String message = String.valueOf(throwsOf(IllegalStateException.class, () ->
                env.inTransaction(() -> {
                    env.write("res.partner", List.of(id), Map.of("name", "Beta"));
                    env.write("res.partner", List.of(id), Map.of("name", "Gamma"));
                    throw new IllegalStateException("abort");
                })));
        isTrue("rollback propagates the failure", message.contains("abort"));
        eq(env.read("res.partner", id, "name"), "Acme");
        eq(env.store.getField("res.partner", id, "name"), "Acme");
        eq(original.get("name"), "Acme");
        throwsOf(UnsupportedOperationException.class,
                () -> env.store.get("res.partner", id).put("name", "Mutated"));
    }
}
