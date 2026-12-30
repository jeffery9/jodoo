package jodoo.core.module;

import jodoo.core.meta.AiAgentSpec;
import jodoo.core.meta.AiProviderSpec;
import jodoo.core.meta.AiSkillSpec;
import jodoo.core.meta.AiToolSpec;
import jodoo.core.meta.Call;
import jodoo.core.meta.Constraint;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.HandoffChannelSpec;
import jodoo.core.meta.Method;
import jodoo.core.meta.MethodKind;
import jodoo.core.orm.Record;
import jodoo.core.ir.ServerActionHandler;

import java.util.List;

/**
 * Java business-logic entry point shipped inside an Odoo-style addon package.
 *
 * <p>Addons declare implementation classes in {@code manifest.toml} via the
 * {@code code = ["..."]} key. Each class is loaded from the classpath by
 * {@link AddonPackage} and instantiated through a public no-argument constructor;
 * no runtime source compilation, class generation or third-party scripting engine
 * is involved. The compiled classes are part of the ordinary build output.</p>
 *
 * <p>Code can declare whole models (fields and {@code rec_name}) through
 * {@link #models()}, named method layers through {@link #methods()}, and HTTP
 * controller routes through {@link #controllers()}. Model definitions and method
 * layers are published through the ordinary {@code ModuleManager} lifecycle;
 * method layers are appended as the outermost layers of the target model's
 * ordered method chain, so they can override declarative {@code AddonMethod}
 * layers or base methods and delegate with {@link Call#invokeSuper(Object...)}.
 * All ORM calls receive the caller's {@link jodoo.core.orm.Env}, preserving
 * generation pinning and three-layer access control. An addon can also contribute
 * AI tools, model-provider factories and agent skills through {@link #aiTools()},
 * {@link #aiProviders()} and {@link #aiSkills()}; these are published with the same Registry generation
 * and withdrawn on uninstall.</p>
 */
public interface AddonCode extends ModuleHook {
    /** Addon name this implementation contributes to; must match the manifest name. */
    String addon();

    /** Java-defined models (fields and rec_name), in declaration order. */
    default List<ModelSpec> models() { return List.of(); }

    /** Odoo _inherit-style in-place extensions of existing models, in declaration order. */
    default List<ExtensionSpec> extensions() { return List.of(); }

    /** Named Java method layers added to models, in declaration order. */
    default List<MethodSpec> methods() { return List.of(); }

    /**
     * Explicitly declared developer model classes (static {@code _name} or
     * {@code _inherit}) contributed by this addon, in declaration order.
     */
    default List<Class<? extends Record<?>>> modelClasses() { return List.of(); }

    /** Java-defined HTTP controller routes, in declaration order. */
    default List<AddonController> controllers() { return List.of(); }

    /** Odoo-named {@code @route} controller classes compiled through {@code ControllerRegistry}. */
    default List<Class<? extends jodoo.core.http.Controller>> controllerClasses() { return List.of(); }

    /** Compiled Java handlers for {@code ir.actions.server} rows, in declaration order. */
    default List<ServerActionSpec> serverActions() { return List.of(); }

    /** AI tools exposed to the bounded agent loop, in declaration order. */
    default List<AiToolSpec> aiTools() { return List.of(); }

    /** AI model-provider factories contributed by this addon, in declaration order. */
    default List<AiProviderSpec> aiProviders() { return List.of(); }

    /** R47 internal agent roles published with this generation. */
    default List<AiAgentSpec> aiRoles() { return List.of(); }

    /** Generation-scoped agent skills published with this addon. */
    default List<AiSkillSpec> aiSkills() { return List.of(); }

    /** Generation-scoped handoff channel adapters published with this addon. */
    default List<HandoffChannelSpec> handoffChannels() { return List.of(); }

    /** One Java-defined model contribution: typed fields, optional rec_name, parents and constraints. */
    record ModelSpec(String name, String recName, List<FieldDef> fields,
                     boolean abstractModel, List<String> inherit,
                     List<jodoo.core.meta.SqlConstraintDef> sqlConstraints, boolean immutable) {
        public ModelSpec(String name, String recName, List<FieldDef> fields) {
            this(name, recName, fields, false, List.of(), List.of(), false);
        }
        public ModelSpec(String name, String recName, List<FieldDef> fields,
                         boolean abstractModel) {
            this(name, recName, fields, abstractModel, List.of(), List.of(), false);
        }
        public ModelSpec(String name, String recName, List<FieldDef> fields,
                         boolean abstractModel, List<String> inherit) {
            this(name, recName, fields, abstractModel, inherit, List.of(), false);
        }
        public ModelSpec {
            if (name == null || !MODEL.matcher(name).matches())
                throw new IllegalArgumentException("invalid model name: " + name);
            if (recName != null && !METHOD.matcher(recName).matches())
                throw new IllegalArgumentException("invalid rec_name: " + recName);
            fields = fields == null ? List.of() : List.copyOf(fields);
            inherit = inherit == null ? List.of() : List.copyOf(inherit);
            sqlConstraints = sqlConstraints == null ? List.of() : List.copyOf(sqlConstraints);
            for (FieldDef f : fields)
                if (f == null || !METHOD.matcher(f.name).matches())
                    throw new IllegalArgumentException("invalid field in model: " + name);
            for (String parent : inherit)
                if (parent == null || !MODEL.matcher(parent).matches())
                    throw new IllegalArgumentException("invalid inherit for model " + name
                            + ": " + parent);
        }
    }

    /**
     * One Odoo {@code _inherit}-style delta on a model owned by the core or by
     * another addon. Only additive fields, {@code rec_name} and constraints are
     * declared; the delta is published through {@code ModelDef.extendFor} and
     * withdrawn with the addon's generation on uninstall.
     */
    record ExtensionSpec(String inherit, String recName, List<FieldDef> fields,
                         List<Constraint> constraints) {
        public ExtensionSpec(String inherit, List<FieldDef> fields) {
            this(inherit, null, fields, List.of());
        }
        public ExtensionSpec {
            if (inherit == null || !MODEL.matcher(inherit).matches())
                throw new IllegalArgumentException("invalid extension inherit: " + inherit);
            if (recName != null && !METHOD.matcher(recName).matches())
                throw new IllegalArgumentException("invalid extension rec_name: " + recName);
            fields = fields == null ? List.of() : List.copyOf(fields);
            constraints = constraints == null ? List.of() : List.copyOf(constraints);
            java.util.Set<String> names = new java.util.HashSet<>();
            for (FieldDef f : fields) {
                if (f == null || !METHOD.matcher(f.name).matches())
                    throw new IllegalArgumentException("invalid field in extension: " + inherit);
                if (!names.add(f.name))
                    throw new IllegalArgumentException("duplicate extension field: " + f.name);
            }
            for (Constraint c : constraints) {
                if (c == null || c.method() == null || !METHOD.matcher(c.method()).matches())
                    throw new IllegalArgumentException("invalid extension constraint: " + inherit);
            }
        }
    }

    /** One named method layer bound to a model, with an optional declared dispatch kind. */
    record MethodSpec(String model, String name, Method body, MethodKind kind) {
        public MethodSpec(String model, String name, Method body) {
            this(model, name, body, MethodKind.UNDECLARED);
        }
        public MethodSpec {
            if (model == null || !MODEL.matcher(model).matches())
                throw new IllegalArgumentException("invalid method model: " + model);
            if (name == null || !METHOD.matcher(name).matches())
                throw new IllegalArgumentException("invalid method name: " + name);
            if (body == null) throw new IllegalArgumentException("method body is required: " + name);
            if (kind == null) throw new IllegalArgumentException("method kind is required: " + name);
            if (kind != MethodKind.UNDECLARED && jodoo.core.orm.CrudMethods.isCanonical(name))
                throw new IllegalArgumentException("CRUD override cannot declare a kind: " + name);
        }
    }

    java.util.regex.Pattern MODEL = java.util.regex.Pattern.compile(
            "[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");
    java.util.regex.Pattern METHOD = java.util.regex.Pattern.compile("[a-z_][a-z0-9_]*");
}
