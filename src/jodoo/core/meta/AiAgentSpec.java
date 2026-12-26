package jodoo.core.meta;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * R47 generation-scoped declaration of an internal agent role. A role maps to a
 * dedicated non-interactive {@code res.users} principal and declares deterministic
 * inbound message routing criteria plus a tool subset. This type lives in {@code meta}
 * so it carries only neutral string data and never imports {@code agent} or {@code message}.
 */
public record AiAgentSpec(String name, String description, String messageKind, String domain,
                          String model, String xmlid, List<String> allowedTools,
                          String providerName, String handoffPolicy) {
    public static final Pattern NAME = Pattern.compile("^[a-z][a-z0-9_.-]{0,39}$");
    private static final Set<String> HANDOFF_POLICIES = Set.of("human", "dead_letter", "auto");

    public AiAgentSpec(String name, String description, String messageKind, String domain,
                       String model, String xmlid, List<String> allowedTools) {
        this(name, description, messageKind, domain, model, xmlid, allowedTools, null, "human");
    }

    public AiAgentSpec {
        if (name == null || !NAME.matcher(name).matches())
            throw new IllegalArgumentException("invalid AI agent role name: " + name);
        if (description == null || description.isBlank() || description.length() > 256)
            throw new IllegalArgumentException("AI agent role description is required");
        if (messageKind == null || messageKind.isBlank() || messageKind.length() > 64)
            throw new IllegalArgumentException("AI agent message kind is required");
        if (domain != null && domain.length() > 64)
            throw new IllegalArgumentException("AI agent domain is too long");
        if (model != null && model.length() > 128)
            throw new IllegalArgumentException("AI agent model is too long");
        if (xmlid != null && xmlid.length() > 256)
            throw new IllegalArgumentException("AI agent xmlid is too long");
        if (allowedTools == null || allowedTools.isEmpty())
            throw new IllegalArgumentException("AI agent allowedTools must be non-empty");
        Set<String> unique = new LinkedHashSet<>();
        for (String tool : allowedTools) {
            if (tool == null || !NAME.matcher(tool).matches())
                throw new IllegalArgumentException("invalid AI agent tool name: " + tool);
            unique.add(tool);
        }
        allowedTools = List.copyOf(unique);
        if (providerName != null && !NAME.matcher(providerName).matches())
            throw new IllegalArgumentException("invalid AI agent provider name: " + providerName);
        if (handoffPolicy == null || !HANDOFF_POLICIES.contains(handoffPolicy))
            throw new IllegalArgumentException("invalid AI agent handoff policy: " + handoffPolicy);
        if (domain != null && domain.isBlank()) domain = null;
        if (model != null && model.isBlank()) model = null;
        if (xmlid != null && xmlid.isBlank()) xmlid = null;
        if (providerName != null && providerName.isBlank()) providerName = null;
    }

    /** Deterministic, non-interactive login of the dedicated res.users principal. */
    public String agentLogin() { return "agent." + name; }

    /** All declared non-null criteria must match; null criteria are unconstrained. */
    public boolean matches(String kind, String candidateDomain, String candidateModel,
                           String candidateXmlid) {
        if (kind == null || !messageKind.equals(kind)) return false;
        if (domain != null && !domain.equals(candidateDomain)) return false;
        if (model != null && !model.equals(candidateModel)) return false;
        return xmlid == null || xmlid.equals(candidateXmlid);
    }

    /** Allowlisted criteria keys accepted from an untrusted message envelope. */
    public static List<String> CRITERIA_KEYS() {
        return List.of("message_kind", "domain", "model", "xmlid");
    }
}
