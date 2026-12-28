package jodoo.addons.model_api_demo.models;

import java.util.Map;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

public class DemoNote extends Record<DemoNote> {
    public static final String _name = "demo.note";
    public static final Field<String> name = fields.Char().required();
    public static final Field<String> body = fields.Char();

    public int create(Map<String, Object> vals) throws Exception {
        Map<String, Object> next = new LinkedHashMap<>(vals);
        Object value = next.get("name");
        next.put("name", (value == null ? "note" : String.valueOf(value)) + ":cls");
        Object id = invokeSuper(next);
        if (!(id instanceof Number n))
            throw new IllegalStateException("base create did not return an id");
        return n.intValue();
    }

    public boolean write(List<Integer> ids, Map<String, Object> vals) throws Exception {
        if ("deny".equals(vals.get("name")))
            throw new IllegalArgumentException("write denied");
        return Boolean.TRUE.equals(invokeSuper(ids, vals));
    }

    public boolean unlink(List<Integer> ids) throws Exception {
        for (DemoNote note : env().of(DemoNote.class).browse(ids)) {
            Object value = note.get(name);
            if (value != null && String.valueOf(value).startsWith("locked"))
                throw new IllegalArgumentException("cannot unlink " + note.id());
        }
        return Boolean.TRUE.equals(invokeSuper(ids));
    }

    public List<Map<String, Object>> read(List<Integer> ids, List<String> fields) throws Exception {
        Object result = invokeSuper(ids, fields);
        if (!(result instanceof List<?> rows))
            throw new IllegalStateException("base read did not return rows");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : rows) {
            if (!(item instanceof Map<?, ?> row)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) row);
            Object body = copy.get("body");
            if (body instanceof String text) copy.put("body", text.toUpperCase(Locale.ROOT));
            if (copy.get("id") instanceof Number id)
                // Typed get inside a read override must bypass the active override.
                copy.put("name", env().of(DemoNote.class).browse(id.intValue()).get(name));
            out.add(copy);
        }
        return out;
    }

    public List<Integer> search(List<Object> domain, Map<String, Object> kw) throws Exception {
        List<Object> next = new ArrayList<>();
        if (domain != null) next.addAll(domain);
        if (!next.isEmpty()) next.add(0, "&");
        next.add(List.of("name", "not ilike", "%hide%"));
        Object result = invokeSuper(next, kw);
        if (!(result instanceof List<?> list))
            throw new IllegalStateException("base search did not return a list");
        List<Integer> ids = new ArrayList<>();
        for (Object item : list) ids.add(((Number) item).intValue());
        return ids;
    }

    public int searchCount(List<Object> domain, Map<String, Object> kw) throws Exception {
        Object result = invokeSuper(domain, kw);
        if (!(result instanceof Number n))
            throw new IllegalStateException("base search_count did not return a number");
        return n.intValue() + 10;
    }

    public List<Map<String, Object>> searchRead(List<Object> domain, List<String> fields,
                                                Map<String, Object> kw) throws Exception {
        Object result = invokeSuper(domain, fields, kw);
        if (!(result instanceof List<?> rows))
            throw new IllegalStateException("base search_read did not return rows");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : rows) {
            if (!(item instanceof Map<?, ?> row)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) row);
            Object body = copy.get("body");
            if (body instanceof String text) copy.put("body", text.toUpperCase(Locale.ROOT));
            out.add(copy);
        }
        return out;
    }

    public List<Map<String, Object>> readGroup(List<String> groupby, List<String> aggregates,
                                               List<Object> domain, Map<String, Object> kw)
            throws Exception {
        if (domain != null && domain.contains(List.of("name", "=", "boom")))
            throw new IllegalArgumentException("read_group denied");
        Object result = invokeSuper(groupby, aggregates, domain, kw);
        if (!(result instanceof List<?> rows))
            throw new IllegalStateException("base read_group did not return rows");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : rows) {
            if (!(item instanceof Map<?, ?> row)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) row);
            out.add(copy);
        }
        return out;
    }

    public List<Map<String, Object>> nameGet(List<Integer> ids) throws Exception {
        Object result = invokeSuper(ids);
        if (!(result instanceof List<?> rows))
            throw new IllegalStateException("base name_get did not return rows");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : rows) {
            if (!(item instanceof Map<?, ?> row)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) row);
            Object name = copy.get("name");
            copy.put("name", "N:" + name);
            out.add(copy);
        }
        return out;
    }

    public List<Map<String, Object>> nameSearch(String needle, List<Object> domain,
                                                int limit, String operator) throws Exception {
        Object result = invokeSuper(needle, domain, limit, operator);
        if (!(result instanceof List<?> rows))
            throw new IllegalStateException("base name_search did not return rows");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : rows) {
            if (!(item instanceof Map<?, ?> row)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) row);
            Object name = copy.get("name");
            copy.put("name", "S:" + name);
            out.add(copy);
        }
        return out;
    }
}
