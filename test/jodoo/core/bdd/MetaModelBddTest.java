package jodoo.core.bdd;

import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.orm.Env;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/meta_model.feature. */
public class MetaModelBddTest {
    @Test("Given a meta-enabled runtime; when I define x.ticket through ir.model; then generation is 2")
    public void metaModelDefineThroughIrModel() throws Exception {
        Fixtures.Runtime r = meta();
        createMetaRecord(r, MetaModelDefs.IR_MODEL, modelSpec("x.ticket", "title", "char", "qty", "integer"));
        eq(r.mgr().generation(), 2L);
        eq(r.reg().model("x.ticket").fields.get("title").type, FieldType.CHAR);
        eq(r.reg().model("x.ticket").fields.get("qty").type, FieldType.INTEGER);
    }

    @Test("Given x.ticket; when I add x_flag through ir.model.fields; then generation is 3")
    public void metaModelAddFieldThroughIrModelFields() throws Exception {
        Fixtures.Runtime r = meta();
        createMetaRecord(r, MetaModelDefs.IR_MODEL, modelSpec("x.ticket", "title", "char"));
        createMetaRecord(r, MetaModelDefs.IR_MODEL_FIELD, Map.of(
                "model_id", modelId(r.env(), "x.ticket"), "name", "x_flag", "ttype", "char"));
        eq(r.mgr().generation(), 3L);
        eq(r.reg().model("x.ticket").fields.get("x_flag").type, FieldType.CHAR);
    }

    @Test("Given x.ticket; when I attempt to define it again; then already exists and generation stays 2")
    public void metaModelRejectDuplicateDeclaration() throws Exception {
        Fixtures.Runtime r = meta();
        createMetaRecord(r, MetaModelDefs.IR_MODEL, modelSpec("x.ticket", "title", "char"));
        Throwable err = throwsOf(IllegalArgumentException.class,
                () -> createMetaRecord(r, MetaModelDefs.IR_MODEL, modelSpec("x.ticket", "note", "text")));
        isTrue(err.getMessage().contains("already exists"));
        eq(r.mgr().generation(), 2L);
    }

    @Test("Given a meta-enabled runtime; then base declarations cannot be unlinked or rewritten")
    public void metaModelBaseImmutable() throws Exception {
        Fixtures.Runtime r = meta();
        int mid = modelId(r.env(), "res.partner");
        MetaAdmin admin = new MetaAdmin(r.mgr(), r.store(), jodoo.core.orm.EnvRecordOps.factory(r.mgr(), r.store()));
        Env e = new Env(r.reg(), r.store());
        Throwable unlink = throwsOf(IllegalArgumentException.class,
                () -> admin.handleRpc(MetaModelDefs.IR_MODEL, "unlink",
                        List.of(List.of(mid)), Map.of()));
        isTrue(unlink.getMessage().contains("cannot unlink base model"));
        Throwable write = throwsOf(IllegalArgumentException.class,
                () -> admin.handleRpc(MetaModelDefs.IR_MODEL, "write",
                        List.of(List.of(mid), Map.of("model", "x.hack")), Map.of()));
        isTrue(write.getMessage().contains("cannot alter base model"));
        eq(r.mgr().generation(), 1L);
    }
}
