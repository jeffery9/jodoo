package jodoo.core.http;

import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AgentDefs;
import jodoo.core.ir.AutomationDefs;
import jodoo.core.ir.AutomationService;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.IrModuleDefs;
import jodoo.core.ir.SequenceDefs;
import jodoo.core.orm.FlexDefs;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.res.DecimalPrecisionDefs;
import jodoo.core.res.ResDefs;
import jodoo.core.res.ResourceCalendarDefs;
import jodoo.core.worker.WorkerDefs;

import java.util.ArrayList;
import java.util.List;

/**
 * Composition-root presets assembling the opt-in Odoo model families on top of
 * {@link RegistryManager}. Kept above the metadata layer so {@code meta} never
 * imports concrete {@code ir}/{@code res}/{@code worker} declarations.
 */
public final class RegistryPresets {
    private RegistryPresets() {}

    /** Creates a manager whose base defs include the ir.model meta-model family. */
    public static RegistryManager withMetaModels(List<ModelDef> base) {
        List<ModelDef> all = new ArrayList<>(MetaModelDefs.defs());
        all.addAll(base);
        return new RegistryManager(all);
    }

    /** Creates a manager with ir.model*, ir.ui.view, ir.ui.menu, ir.actions* and ir.module* infrastructure. */
    public static RegistryManager withIrModels(List<ModelDef> base) {
        List<ModelDef> all = new ArrayList<>(MetaModelDefs.defs());
        all.addAll(IrDefs.defs());
        all.addAll(IrModuleDefs.defs());
        all.addAll(SequenceDefs.defs());
        all.addAll(FlexDefs.defs());
        all.addAll(AutomationDefs.defs());
        all.addAll(AgentDefs.defs());
        all.addAll(base);
        return new RegistryManager(all).automationHook(AutomationService::run);
    }

    /** Creates a manager with meta, IR and Odoo base res.* infrastructure. */
    public static RegistryManager withResModels(List<ModelDef> base) {
        List<ModelDef> all = new ArrayList<>(MetaModelDefs.defs());
        all.addAll(IrDefs.defs());
        all.addAll(IrModuleDefs.defs());
        all.addAll(SequenceDefs.defs());
        all.addAll(FlexDefs.defs());
        all.addAll(AutomationDefs.defs());
        all.addAll(AgentDefs.defs());
        all.addAll(ResDefs.defs());
        all.addAll(ResourceCalendarDefs.defs());
        all.addAll(DecimalPrecisionDefs.defs());
        all.addAll(AclDefs.defs());
        all.addAll(base);
        return new RegistryManager(all).automationHook(AutomationService::run);
    }

    /** Creates a manager with the worker queue and ir.cron definitions. */
    public static RegistryManager withWorkerModels(List<ModelDef> base) {
        List<ModelDef> all = new ArrayList<>(WorkerDefs.defs());
        all.addAll(base);
        return new RegistryManager(all);
    }
}
