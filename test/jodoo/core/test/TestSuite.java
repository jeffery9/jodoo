package jodoo.core.test;

import java.util.List;

/** Explicit regression suite: one class per subsystem boundary. */
public final class TestSuite {
    private TestSuite() {}

    public static final List<Class<?>> CLASSES = List.of(
            jodoo.core.bdd.DynamicSchemaBddTest.class,
            jodoo.core.bdd.InheritanceBddTest.class,
            jodoo.core.bdd.OrmBddTest.class,
            jodoo.core.bdd.MetaModelBddTest.class,
            jodoo.core.bdd.XmlidBddTest.class,
            jodoo.core.bdd.ModulesBddTest.class,
            jodoo.core.bdd.RpcBddTest.class,
            jodoo.core.bdd.IrUiViewBddTest.class,
            jodoo.core.bdd.IrUiMenuBddTest.class,
            jodoo.core.bdd.IrActionsBddTest.class,
            jodoo.core.bdd.ResPartnerBddTest.class,
            jodoo.core.bdd.ResCompanyBddTest.class,
            jodoo.core.bdd.ResUsersGroupsBddTest.class,
            jodoo.core.bdd.ResMiscBddTest.class,
            jodoo.core.bdd.IrModuleBddTest.class,
            jodoo.core.bdd.AccessControlBddTest.class,
            jodoo.core.bdd.IrAttachmentBddTest.class,
            jodoo.core.bdd.RegistrySyncBddTest.class,
            jodoo.core.bdd.WorkerRolesBddTest.class,
            jodoo.core.bdd.ConcurrencyScalingBddTest.class,
            jodoo.core.bdd.ConfigurationBddTest.class,
            jodoo.core.bdd.ServerWorkerBddTest.class,
            MetadataTest.class,
            ValuesJsonTest.class,
            ExprDomainTest.class,
            StoreCrudTest.class,
            ComputeConstraintTest.class,
            EvolutionTest.class,
            DynamicSchemaTest.class,
            InheritanceTest.class,
            MixinTest.class,
            jodoo.core.orm.OrmTest.class,
            jodoo.core.orm.XmlIdTest.class,
            jodoo.core.runtime.ConnectionPoolTest.class,
            jodoo.core.module.ModuleManagerTest.class,
            jodoo.core.meta.MetaModelTest.class,
            jodoo.core.meta.MetaRpcTest.class,
            jodoo.core.runtime.PgRegistrySignalTest.class,
            jodoo.core.meta.DeclarativeModelDefCodecTest.class,
            jodoo.core.runtime.RegistrySyncTest.class,
            jodoo.core.http.ConcurrencyTest.class,
            jodoo.core.runtime.WorkerPoolTest.class,
            jodoo.core.config.ConfigTest.class,
            jodoo.core.http.ServerTest.class,
            jodoo.core.worker.WorkerTest.class,
            jodoo.core.ir.IrModelTest.class,
            jodoo.core.ir.IrModuleTest.class,
            jodoo.core.ir.AclServiceTest.class,
            jodoo.core.ir.IrAttachmentTest.class,
            jodoo.core.res.ResModelTest.class,
            RpcServerTest.class
    );
}
