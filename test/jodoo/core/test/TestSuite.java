package jodoo.core.test;

import java.util.List;

/** Explicit regression suite: one class per subsystem boundary. */
public final class TestSuite {
    private TestSuite() {}

    public static final List<Class<?>> CLASSES = List.of(
            BddScenarioTest.class,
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
            jodoo.core.ir.IrModelTest.class,
            jodoo.core.res.ResModelTest.class,
            RpcServerTest.class
    );
}
