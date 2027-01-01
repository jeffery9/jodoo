package jodoo.core.meta;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.store.Json;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.OnDelete;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Full declarative round-trip and method-layer omission for the registry journal codec. */
public class DeclarativeModelDefCodecTest {
    @Test("A full declarative ModelDef round-trips all field, constraint and inheritance attributes")
    public void fullRoundTrip() {
        ModelDef def = ModelDef.define("dyn_mod", "sync.demo")
                .inherit("base.mixin")
                .recName("name")
                .recNamesSearch("name", "code")
                .abstractModel(false)
                .delegate("res.partner", "partner_id")
                .field(FieldDef.of("name", FieldType.CHAR).label("Display Name")
                        .required(true).readonly(true).defaultValue("unnamed").build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("draft", "done").defaultValue("draft").build())
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE).comodel("res.partner")
                        .inverse("demo_ids").ondelete(OnDelete.RESTRICT).build())
                .field(FieldDef.of("total", FieldType.FLOAT)
                        .compute("amount * qty", "amount", "qty").store(true).build())
                .constraint(List.of("name"), "check_name")
                .method("ping", (c, a) -> "pong")
                .build();
        String json = DeclarativeModelDefCodec.encode(List.of(def));
        List<ModelDef> decoded = DeclarativeModelDefCodec.decode(json);
        eq(decoded.size(), 1);
        ModelDef d = decoded.get(0);
        eq(d.module, "dyn_mod");
        eq(d.name, "sync.demo");
        eq(d.inherit, List.of("base.mixin"));
        eq(d.recName, "name");
        eq(d.recNamesSearch, List.of("name", "code"));
        eq(d.abstractModel, false);
        eq(d.delegates, Map.of("res.partner", "partner_id"));
        eq(d.fields.size(), 4);
        eq(d.fields.get(0).label, "Display Name");
        isTrue(d.fields.get(0).required);
        isTrue(d.fields.get(0).readonly);
        eq(d.fields.get(0).defaultValue, "unnamed");
        eq(d.fields.get(1).type, FieldType.SELECTION);
        eq(d.fields.get(1).selection, List.of("draft", "done"));
        eq(d.fields.get(2).comodel, "res.partner");
        eq(d.fields.get(2).inverse, "demo_ids");
        eq(d.fields.get(2).ondelete, OnDelete.RESTRICT);
        eq(d.fields.get(3).compute, "amount * qty");
        eq(d.fields.get(3).depends, List.of("amount", "qty"));
        eq(d.constraints.size(), 1);
        eq(d.constraints.get(0).fields(), List.of("name"));
        eq(d.constraints.get(0).method(), "check_name");
        isTrue(d.methods.isEmpty());
    }

    @Test("Extended field attributes round-trip through the JSON codec")
    public void extendedFieldAttributesRoundTrip() {
        ModelDef def = ModelDef.define("dyn_mod", "sync.extended")
                .field(FieldDef.of("amount", FieldType.MONETARY).digits(2)
                        .currencyField("currency_id").groups("base.group_user").track(true).build())
                .field(FieldDef.of("code", FieldType.CHAR).companyDependent(true)
                        .translate(true).mask("email", "base.group_system")
                        .protect("encrypt", "sync.key").build())
                .field(FieldDef.of("total", FieldType.FLOAT)
                        .computeMethod("_compute_total", "amount").computeVoid(true).build())
                .field(FieldDef.of("geom", FieldType.GEOMETRY).srid(3857)
                        .geometryType("POINT").build())
                .build();
        List<ModelDef> decoded = DeclarativeModelDefCodec.decode(
                DeclarativeModelDefCodec.encode(List.of(def)));
        eq(decoded.size(), 1);
        eq(decoded.get(0).fields.size(), 4);
        FieldDef amount = decoded.get(0).fields.get(0);
        eq(amount.digits, 2);
        eq(amount.currencyField, "currency_id");
        eq(amount.groups, List.of("base.group_user"));
        isTrue(amount.track);
        FieldDef code = decoded.get(0).fields.get(1);
        isTrue(code.companyDependent);
        isTrue(code.translate);
        eq(code.maskPolicy, "email");
        eq(code.revealGroups, List.of("base.group_system"));
        eq(code.protectMode, "encrypt");
        eq(code.keyId, "sync.key");
        FieldDef total = decoded.get(0).fields.get(2);
        eq(total.computeMethod, "_compute_total");
        isTrue(total.computeVoid);
        eq(total.depends, List.of("amount"));
        FieldDef geom = decoded.get(0).fields.get(3);
        eq(geom.srid, 3857);
        eq(geom.geometryType, "POINT");
    }

    @Test("Invalid payloads are rejected with descriptive errors")
    public void invalidPayloads() {
        Throwable badRoot = throwsOf(IllegalArgumentException.class,
                () -> DeclarativeModelDefCodec.decode("{}"));
        isTrue(badRoot.getMessage().contains("JSON array"), badRoot.getMessage());
        Throwable badFields = throwsOf(IllegalArgumentException.class,
                () -> DeclarativeModelDefCodec.decode("[{\"name\":\"x.demo\"}]"));
        isTrue(badFields.getMessage().contains("fields list"), badFields.getMessage());
        Throwable badType = throwsOf(IllegalArgumentException.class,
                () -> DeclarativeModelDefCodec.decode(Json.stringify(List.of(Map.of(
                        "name", "x.demo", "fields", List.of(Map.of("name", "f", "type", "NOPE")))))));
        notNull(badType);
    }
}
