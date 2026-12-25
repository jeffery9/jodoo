package jodoo.core.integration;

import jodoo.core.ir.IrDefs;
import jodoo.core.orm.Env;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * R34 database neutralization ({@code is_neutralized}): one shared kill switch for
 * every external-integration boundary on a production database copy. The flag is
 * persisted in {@code ir.config_parameter} and may also be forced at startup/config
 * time; neither is overridable by {@code sudo()} or {@code uid=1}.
 */
public final class Neutralization {
    public static final String PARAM = "database.is_neutralized";
    /** Startup/CLI override, deliberately outside R31 live-reloadable config keys. */
    public static final String CONFIG_KEY = "jodoo.database.is_neutralized";

    private static volatile Boolean configOverride;

    private Neutralization() {}

    /** Raised when an external integration is attempted on a neutralized database. */
    public static final class NeutralizedException extends IllegalStateException {
        public NeutralizedException(String message) { super(message); }
    }

    public static void setConfigOverride(Boolean override) { configOverride = override; }

    public static boolean configOverride() {
        Boolean override = configOverride;
        if (override != null) return override;
        String sys = System.getProperty(CONFIG_KEY);
        return sys != null && isTrue(sys);
    }

    /** True when either the startup override or the persisted database flag is set. */
    public static boolean isNeutralized(Env env) {
        return configOverride() || dbNeutralized(env);
    }

    private static boolean dbNeutralized(Env env) {
        if (env == null || env.reg == null || env.store == null) return false;
        Env root = env.sudo();
        if (root.reg.model(IrDefs.IR_CONFIG_PARAMETER) == null) return false;
        for (Map<String, Object> row : root.searchRead(IrDefs.IR_CONFIG_PARAMETER,
                List.of(List.of("key", "=", PARAM)), List.of("value"))) {
            if (isTrue(String.valueOf(row.get("value")))) return true;
        }
        return false;
    }

    /** Shared choke point for all outbound external integration boundaries. */
    public static void assertEgressAllowed(Env env, String boundary) {
        if (isNeutralized(env))
            throw new NeutralizedException("external egress blocked (" + boundary(boundary)
                    + "): database is neutralized");
    }

    /** Shared choke point for all inbound external callbacks and webhooks. */
    public static void assertInboundAllowed(Env env, String boundary) {
        if (isNeutralized(env))
            throw new NeutralizedException("inbound external request blocked (" + boundary(boundary)
                    + "): database is neutralized");
    }

    /** Variant for Env-free providers (startup override only). */
    public static void assertEgressAllowedConfig(String boundary) {
        if (configOverride())
            throw new NeutralizedException("external egress blocked (" + boundary(boundary)
                    + "): database is neutralized");
    }

    /** Variant for Env-free providers (startup override only). */
    public static void assertInboundAllowedConfig(String boundary) {
        if (configOverride())
            throw new NeutralizedException("inbound external request blocked (" + boundary(boundary)
                    + "): database is neutralized");
    }

    /**
     * Explicitly enables or restores neutralization, writing an audit row with the
     * actor, previous state, new state and timestamp. Returns the previous state.
     */
    public static boolean setNeutralized(Env root, boolean value, String actor) throws Exception {
        requireSuperuser(root);
        Env sudo = root.sudo();
        boolean previous = dbNeutralized(sudo);
        String now = Instant.now().toString();
        String stored = value ? "true" : "false";
        List<Map<String, Object>> existing = sudo.searchRead(IrDefs.IR_CONFIG_PARAMETER,
                List.of(List.of("key", "=", PARAM)), List.of("id", "value"));
        if (existing.isEmpty()) {
            sudo.create(IrDefs.IR_CONFIG_PARAMETER, Map.of("key", PARAM, "value", stored,
                    "write_uid", root.uid, "write_date", now));
        } else {
            Object id = existing.get(0).get("id");
            sudo.write(IrDefs.IR_CONFIG_PARAMETER, List.of(((Number) id).intValue()),
                    Map.of("value", stored, "write_uid", root.uid, "write_date", now));
        }
        sudo.create(IrDefs.IR_NEUTRALIZATION_LOG, Map.of(
                "actor", actor == null || actor.isBlank() ? "system" : actor,
                "previous_state", previous, "new_state", value,
                "timestamp", now, "boundary", "database"));
        return previous;
    }

    /** Privileged admin RPC actions for reading and toggling neutralization. */
    public static Map<String, Object> handleAdmin(String action, Map<String, Object> req,
                                                   Env root) throws Exception {
        if (!"get_neutralization".equals(action) && !"set_neutralization".equals(action))
            return null;
        requireSuperuser(root);
        if ("get_neutralization".equals(action))
            return Map.of("is_neutralized", isNeutralized(root), "config_override", configOverride());
        Object raw = req == null ? null : req.get("neutralized");
        boolean value = raw instanceof Boolean b ? b : isTrue(String.valueOf(raw));
        String actor = req == null || req.get("actor") == null
                ? "admin" : String.valueOf(req.get("actor"));
        boolean previous = setNeutralized(root, value, actor);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("previous", previous);
        out.put("is_neutralized", isNeutralized(root));
        out.put("actor", actor);
        return out;
    }

    private static void requireSuperuser(Env root) {
        if (root == null || root.uid != Env.SUPERUSER_ID)
            throw new IllegalArgumentException("neutralization requires superuser");
    }

    private static boolean isTrue(String s) {
        return "true".equalsIgnoreCase(s) || "1".equals(s) || "yes".equalsIgnoreCase(s);
    }

    private static String boundary(String boundary) {
        return boundary == null || boundary.isBlank()
                ? "external" : boundary.replaceAll("[^A-Za-z0-9_.:-]", "_");
    }
}
