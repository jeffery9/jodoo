package jodoo.core.module;

import jodoo.core.meta.AiProviderSpec;
import jodoo.core.meta.AiToolSpec;
import jodoo.core.meta.Call;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.Method;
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
 * AI tools and model-provider factories through {@link #aiTools()} and
 * {@link #aiProviders()}; these are published with the same Registry generation
 * and withdrawn on uninstall.</p>
 */
public interface AddonCode extends ModuleHook {
    /** Addon name this implementation contributes to; must match the manifest name. */
    String addon();

    /** Java-defined models (fields and rec_name), in declaration order. */
    default List<ModelSpec> models() { return List.of(); }

    /** Named Java method layers added to models, in declaration order. */
    default List<MethodSpec> methods() { return List.of(); }

    /** Java-defined HTTP controller routes, in declaration order. */
    default List<AddonController> controllers() { return List.of(); }

    /** Compiled Java handlers for {@code ir.actions.server} rows, in declaration order. */
    default List<ServerActionSpec> serverActions() { return List.of(); }

    /** AI tools exposed to the bounded agent loop, in declaration order. */
    default List<AiToolSpec> aiTools() { return List.of(); }

    /** AI model-provider factories contributed by this addon, in declaration order. */
    default List<AiProviderSpec> aiProviders() { return List.of(); }

    /** One Java-defined model contribution: typed fields and optional rec_name. */
    record ModelSpec(String name, String recName, List<FieldDef> fields,
                     boolean abstractModel) {
        public ModelSpec(String name, String recName, List<FieldDef> fields) {
            this(name, recName, fields, false);
        }
        public ModelSpec {
            if (name == null || !MODEL.matcher(name).matches())
                throw new IllegalArgumentException("invalid model name: " + name);
            if (recName != null && !METHOD.matcher(recName).matches())
                throw new IllegalArgumentException("invalid rec_name: " + recName);
            fields = fields == null ? List.of() : List.copyOf(fields);
            for (FieldDef f : fields)
                if (f == null || !METHOD.matcher(f.name).matches())
                    throw new IllegalArgumentException("invalid field in model: " + name);
        }
    }

    /** One named method layer bound to a model. */
    record MethodSpec(String model, String name, Method body) {
        public MethodSpec {
            if (model == null || !MODEL.matcher(model).matches())
                throw new IllegalArgumentException("invalid method model: " + model);
            if (name == null || !METHOD.matcher(name).matches())
                throw new IllegalArgumentException("invalid method name: " + name);
            if (body == null) throw new IllegalArgumentException("method body is required: " + name);
        }
    }

    java.util.regex.Pattern MODEL = java.util.regex.Pattern.compile(
            "[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");
    java.util.regex.Pattern METHOD = java.util.regex.Pattern.compile("[a-z_][a-z0-9_]*");
}
