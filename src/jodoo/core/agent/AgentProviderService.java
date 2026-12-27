package jodoo.core.agent;

import jodoo.core.meta.AiProviderConfig;
import jodoo.core.orm.Env;
import jodoo.core.security.MaskingService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Resolves active stored {@code ai.provider} management records for the core
 * agent runtime. Records are validated through {@link AiProviderConfig} and
 * read on a system environment only for configuration lookup; malformed rows
 * and inactive providers fail closed, and access tokens never leave this
 * lookup toward callers or descriptors.
 */
public final class AgentProviderService {
    public static final String PROVIDER_MODEL = "ai.provider";
    private static final List<String> PROVIDER_FIELDS = List.of("name", "description", "url",
            "model", "access_token", "timeout_millis");

    private AgentProviderService() {}

    /** Active stored provider configurations in deterministic id order. */
    public static List<AiProviderConfig> stored(Env env) {
        if (env == null || env.reg == null || env.reg.model(PROVIDER_MODEL) == null)
            return List.of();
        Env sys = env.sudo();
        List<Integer> ids = new ArrayList<>(
                sys.search(PROVIDER_MODEL, List.of(List.of("active", "=", true))));
        ids.sort(Integer::compareTo);
        List<AiProviderConfig> out = new ArrayList<>();
        for (int id : ids) {
            try {
                List<Map<String, Object>> rows = sys.read(PROVIDER_MODEL, List.of(id),
                        PROVIDER_FIELDS);
                if (rows.isEmpty()) continue;
                Map<String, Object> row = rows.get(0);
                Object timeout = row.get("timeout_millis");
                int timeoutMillis = timeout instanceof Number n
                        ? n.intValue() : AiProviderConfig.DEFAULT_TIMEOUT_MILLIS;
                out.add(new AiProviderConfig(str(row.get("name")), str(row.get("description")),
                        str(row.get("url")), str(row.get("model")),
                        str(row.get("access_token")), timeoutMillis));
            } catch (MaskingService.MaskingException e) {
                // Missing or invalid masking keys fail closed instead of falling back.
                throw e;
            } catch (RuntimeException ignored) {
                // Malformed stored providers fail closed: omitted from resolution.
            }
        }
        return List.copyOf(out);
    }

    /** Resolves one active stored provider by exact name. */
    public static AiProviderConfig require(Env env, String name) {
        if (name == null || name.isBlank())
            throw new IllegalArgumentException("AI provider name is required");
        for (AiProviderConfig config : stored(env))
            if (config.name().equals(name)) return config;
        throw new IllegalArgumentException("unknown AI provider: " + name);
    }

    private static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }
}
