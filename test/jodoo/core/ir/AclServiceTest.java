package jodoo.core.ir;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.http.RegistryPresets;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Unit tests for ACL domain parsing, rule combination and field groups. */
public class AclServiceTest {
    private static RegistryManager manager() {
        List<ModelDef> defs = new java.util.ArrayList<>(Fixtures.resCompatibleModels());
        defs.add(ModelDef.define("base", "acl.unit")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("secret", FieldType.CHAR)
                        .groups("base.group_system,base.group_audit").build())
                .field(FieldDef.of("amount", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("company_id", FieldType.MANY2ONE).comodel("res.company").build())
                .build());
        return RegistryPresets.withResModels(defs);
    }

    @Test("FieldDef.groups preserves ordered group xmlids and supports comma-separated fromMap")
    public void fieldGroupsDeclaration() {
        FieldDef f = FieldDef.of("secret", FieldType.CHAR).groups("base.group_system", "base.group_audit").build();
        eq(f.groups, List.of("base.group_system", "base.group_audit"));
        FieldDef from = FieldDef.fromMap(Map.of("name", "secret", "type", "char",
                "groups", "base.group_system, base.group_audit"));
        eq(from.groups, List.of("base.group_system", "base.group_audit"));
    }

    @Test("Odoo-style single-quoted domain_force with user.company_id.id is parsed into a JSON domain")
    public void parseOdooDomainWithContext() {
        Object parsed = AclService.parseDomain("[('company_id', '=', user.company_id.id)]",
                new AclService.Context(7, 3, List.of(3), List.of(1, 2)));
        eq(parsed, List.of(List.of("company_id", "=", 3)));
    }

    @Test("JSON domain_force with company_ids and boolean literals is parsed")
    public void parseJsonDomain() {
        Object parsed = AclService.parseDomain("[['company_id', 'in', company_ids], ['active', '=', True]]",
                new AclService.Context(7, 3, List.of(3, 4), List.of(1)));
        eq(parsed, List.of(List.of("company_id", "in", List.of(3, 4)), List.of("active", "=", true)));
    }

    @Test("Unsupported Python expressions in domain_force are rejected with a clear error")
    public void rejectUnsupportedExpression() {
        Throwable err = throwsOf(IllegalArgumentException.class, () -> AclService.parseDomain(
                "[('name', '=', user.has_group('base.group_system'))]",
                new AclService.Context(7, 3, List.of(3), List.of(1))));
        isTrue(String.valueOf(err.getMessage()).contains("domain_force"), String.valueOf(err.getMessage()));
    }

    @Test("Rule domain with no active rules is the empty TRUE domain")
    public void noRulesMeansTrue() throws Exception {
        RegistryManager mgr = manager();
        MemoryStore store = new MemoryStore();
        Env root = Env.bootstrap(mgr.current(), store);
        AclService acl = new AclService();
        eq(acl.ruleDomain(root.withUser(9), "acl.unit", "read"), List.of());
    }

    @Test("AccessError reports the model, mode and uid")
    public void accessErrorMessage() {
        AccessError err = new AccessError("read", "acl.unit", 9, List.of("Reader"));
        isTrue(err.getMessage().contains("acl.unit") && err.getMessage().contains("read")
                && err.getMessage().contains("Reader"), err.getMessage());
    }

    @Test("Meta-model projection encodes field groups and decodes them back")
    public void metaProjectionRoundTrip() {
        RegistryManager mgr = manager();
        MemoryStore store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        Env root = new Env(mgr.current(), store);
        List<Map<String, Object>> rows = root.searchRead("ir.model.fields",
                List.of(List.of("name", "=", "secret")), List.of("name", "groups"));
        size(rows, 1);
        eq(rows.get(0).get("groups"), "base.group_system,base.group_audit");
    }
}
