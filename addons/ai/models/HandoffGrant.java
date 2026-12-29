package jodoo.addons.ai.models;

import jodoo.core.store.Json;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Parsed page grant used to evaluate operator Page Operations per
 * {@code docs/AGENT-HANDOFF-PAGE-SPEC.md} (JAH-PAGE-004, JAH-EXEC-001).
 * Evaluation is default-deny: an operation is allowed only when every
 * applicable entry allows it, with domains combined by logical AND and field
 * restrictions intersected.
 */
public final class HandoffGrant {
    public record Entry(String model, Set<String> actions, List<Object> domain,
                        Set<String> fields, Set<Integer> companies) {}

    private final List<Entry> entries;

    private HandoffGrant(List<Entry> entries) {
        this.entries = List.copyOf(entries);
    }

    public List<Entry> entries() { return entries; }

    /** Parses and validates a page grant JSON document. */
    public static HandoffGrant parse(String grantJson) {
        String canonical = HandoffJsonSchema.validateGrant(grantJson);
        Object parsed = Json.parse(canonical);
        List<Entry> out = new ArrayList<>();
        if (parsed instanceof Map<?, ?> root
                && root.get("authorization_details") instanceof List<?> details) {
            for (Object raw : details) {
                if (!(raw instanceof Map<?, ?> map)) continue;
                String model = String.valueOf(map.get("model"));
                Set<String> actions = new LinkedHashSet<>();
                if (map.get("actions") instanceof List<?> list)
                    for (Object action : list) actions.add(String.valueOf(action));
                List<Object> domain = new ArrayList<>();
                if (map.get("domain") instanceof List<?> tokens) {
                    for (Object token : tokens) {
                        if (token instanceof List<?> leaf) {
                            List<Object> copy = new ArrayList<>(leaf.size());
                            for (Object value : leaf) copy.add(value);
                            domain.add(copy);
                        } else {
                            domain.add(token);
                        }
                    }
                }
                Set<String> fields = null;
                if (map.get("fields") instanceof List<?> list && !list.isEmpty()) {
                    fields = new LinkedHashSet<>();
                    for (Object field : list) fields.add(String.valueOf(field));
                    fields = Collections.unmodifiableSet(fields);
                }
                Set<Integer> companies = null;
                if (map.get("companies") instanceof List<?> list && !list.isEmpty()) {
                    companies = new LinkedHashSet<>();
                    for (Object value : list)
                        if (value instanceof Number n) companies.add(n.intValue());
                    companies = Collections.unmodifiableSet(companies);
                }
                out.add(new Entry(model, Collections.unmodifiableSet(actions),
                        List.copyOf(domain), fields, companies));
            }
        }
        return new HandoffGrant(out);
    }

    private List<Entry> matching(String model, String action) {
        List<Entry> out = new ArrayList<>();
        for (Entry entry : entries)
            if (entry.model().equals(model) && entry.actions().contains(action))
                out.add(entry);
        return out;
    }

    /** True when any entry names the model, regardless of action. */
    public boolean hasEntry(String model) {
        for (Entry entry : entries) if (entry.model().equals(model)) return true;
        return false;
    }

    /** True when at least one entry names the model and admits the active company. */
    public boolean coversModel(String model, Integer companyId) {
        for (Entry entry : entries)
            if (entry.model().equals(model) && companyAllowed(entry, companyId)) return true;
        return false;
    }

    /**
     * Evaluates the grant for one model action in the operator's active
     * company. At least one entry must match and every matching entry must
     * admit the company.
     */
    public boolean allows(String model, String action, Integer companyId) {
        List<Entry> entries = matching(model, action);
        if (entries.isEmpty()) return false;
        for (Entry entry : entries)
            if (!companyAllowed(entry, companyId)) return false;
        return true;
    }

    private static boolean companyAllowed(Entry entry, Integer companyId) {
        if (entry.companies() == null) return true;
        return companyId != null && entry.companies().contains(companyId);
    }

    /**
     * Returns the domain restrictions that apply to a model action (one list
     * per matching entry plus a company leaf when the model has a
     * {@code company_id} field). All returned domains are combined by logical
     * AND during evaluation.
     */
    public List<List<Object>> domains(String model, String action, boolean hasCompanyField) {
        List<List<Object>> out = new ArrayList<>();
        for (Entry entry : matching(model, action)) {
            if (entry.domain() != null && !entry.domain().isEmpty())
                out.add(entry.domain());
            if (hasCompanyField && entry.companies() != null)
                out.add(List.of(List.of("company_id", "in", List.copyOf(entry.companies()))));
        }
        return out;
    }

    /**
     * Returns the intersected field restriction for a model action, or
     * {@code null} when every matching entry is unrestricted.
     */
    public Set<String> fields(String model, String action) {
        List<Entry> entries = matching(model, action);
        if (entries.isEmpty()) return Set.of();
        Set<String> restricted = null;
        for (Entry entry : entries) {
            if (entry.fields() == null) continue;
            if (restricted == null) restricted = new LinkedHashSet<>(entry.fields());
            else restricted.retainAll(entry.fields());
        }
        return restricted == null ? null : Collections.unmodifiableSet(restricted);
    }
}
