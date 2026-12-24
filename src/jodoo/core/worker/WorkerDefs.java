package jodoo.core.worker;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;

import java.util.ArrayList;
import java.util.List;

/**
 * Declarative models for the worker subsystem: {@code ir.cron} (scheduling
 * definitions) and {@code jodoo.job} (durable job queue). Opt-in via
 * {@link jodoo.core.meta.RegistryManager#withWorkerModels(List)}.
 */
public final class WorkerDefs {
    public static final String IR_CRON = "ir.cron";
    public static final String JOB = "jodoo.job";

    public static final List<String> JOB_STATES = List.of("ready", "running", "done", "dead");
    public static final List<String> INTERVAL_TYPES =
            List.of("minutes", "hours", "days", "weeks", "months");
    public static final String CRON_KIND = "ir.cron";

    private WorkerDefs() {}

    public static List<String> names() { return List.of(IR_CRON, JOB); }
    public static boolean isWorkerModel(String name) { return name != null && names().contains(name); }

    public static List<ModelDef> defs() {
        List<ModelDef> out = new ArrayList<>();
        out.add(cron());
        out.add(job());
        return out;
    }

    private static ModelDef cron() {
        return ModelDef.define("base", IR_CRON)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("model", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("method", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("args", FieldType.TEXT).defaultValue("[]").build())
                .field(FieldDef.of("interval_type", FieldType.SELECTION)
                        .selection(INTERVAL_TYPES.toArray(String[]::new)).defaultValue("days").build())
                .field(FieldDef.of("interval_number", FieldType.INTEGER).defaultValue(1).build())
                .field(FieldDef.of("numbercall", FieldType.INTEGER).defaultValue(-1).build())
                .field(FieldDef.of("doall", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("nextcall", FieldType.DATETIME).build())
                .field(FieldDef.of("lastcall", FieldType.DATETIME).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("function", "code").defaultValue("function").build())
                .field(FieldDef.of("uid", FieldType.INTEGER).defaultValue(1).build())
                .field(FieldDef.of("failed", FieldType.INTEGER).defaultValue(0).build())
                .build();
    }

    private static ModelDef job() {
        return ModelDef.define("base", JOB)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("kind", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection(JOB_STATES.toArray(String[]::new)).defaultValue("ready").build())
                .field(FieldDef.of("payload", FieldType.TEXT).defaultValue("{}").build())
                .field(FieldDef.of("result", FieldType.TEXT).build())
                .field(FieldDef.of("error", FieldType.TEXT).build())
                .field(FieldDef.of("sequence", FieldType.INTEGER).defaultValue(10).build())
                .field(FieldDef.of("attempts", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("max_attempts", FieldType.INTEGER).defaultValue(3).build())
                .field(FieldDef.of("run_after", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("lease_owner", FieldType.CHAR).build())
                .field(FieldDef.of("lease_epoch", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("lease_until", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("singleton_key", FieldType.CHAR).build())
                .field(FieldDef.of("cron_id", FieldType.MANY2ONE)
                        .comodel(IR_CRON).ondelete("set_null").build())
                .field(FieldDef.of("created_at", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("finished_at", FieldType.INTEGER).defaultValue(0).build())
                .build();
    }
}
