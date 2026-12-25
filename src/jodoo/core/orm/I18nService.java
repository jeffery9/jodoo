package jodoo.core.orm;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.Model;
import jodoo.core.meta.Registry;
import jodoo.core.store.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * R28: pure JDK i18n runtime. Record-level translations are stored inline on
 * the record row ({@code <field>__trans: {lang: value}}) so reads need no
 * translation-table join; reusable code and selection catalogs are parsed from
 * addons/&lt;addon&gt;/i18n/*.json or *.po and cached per Registry generation.
 */
public final class I18nService {
    public static final String DEFAULT_LANG = "en_US";
    /** In-row JSON key suffix holding per-language values for a translated field. */
    static final String TRANS_SUFFIX = "__trans";

    private record Term(String lang, String type, String name, int resId,
                        String src, String value, String state) {
        String key() { return type + "|" + name + (resId > 0 ? "#" + resId : "") + "|" + src; }
    }

    private static final Map<Registry, Map<String, Term>> CATALOGS =
            Collections.synchronizedMap(new WeakHashMap<>());

    private I18nService() {}

    public static String activeLang(Env env) {
        Object lang = env.context().get("lang");
        String s = lang == null ? null : String.valueOf(lang).trim();
        return s == null || s.isEmpty() ? DEFAULT_LANG : s;
    }

    public static boolean isEnglish(String lang) {
        return lang == null || lang.isEmpty() || "en".equals(lang) || lang.startsWith("en_");
    }

    public static boolean isTranslatable(FieldDef f) {
        return f != null && f.translate && (f.type == FieldType.CHAR || f.type == FieldType.TEXT
                || f.type == FieldType.HTML || f.type == FieldType.SELECTION);
    }

    /** Message catalog lookup equivalent to Odoo's _(). */
    public static String gettext(Env env, String src) {
        if (src == null) return null;
        String lang = activeLang(env);
        if (isEnglish(lang)) return src;
        Term t = lookup(env, lang, "code", "_", 0, src);
        return t == null ? src : t.value;
    }

    /** Translates one stored CHAR/TEXT/HTML value using the inline row map, then catalogs. */
    public static Object translateField(Env env, String model, int id, String field, Object value) {
        if (value == null) return null;
        String lang = activeLang(env);
        if (isEnglish(lang)) return value;
        Object inline = env.inlineTranslation(model, id, field, lang);
        if (inline != null) return inline;
        String src = String.valueOf(value);
        Term t = lookup(env, lang, "model", model + "," + field, id, src);
        if (t == null) t = lookup(env, lang, "model", model + "," + field, 0, src);
        return t == null ? src : t.value;
    }

    /** Translates a SELECTION label for the active language. */
    public static String selectionLabel(Env env, String model, String field, String key) {
        if (key == null) return null;
        String lang = activeLang(env);
        if (isEnglish(lang)) return key;
        Term t = lookup(env, lang, "selection", model + "," + field, 0, key);
        return t == null ? key : t.value;
    }

    /** Stores the translated value inline on the record row; returns false for English. */
    public static boolean writeField(Env env, String model, int id, String field, Object value) throws Exception {
        String lang = activeLang(env);
        if (isEnglish(lang) || value == null) return false;
        env.writeTranslation(model, id, field, value);
        return true;
    }

    /** Imports a JSON or PO catalog into the generation's in-memory catalog cache. */
    public static int loadLang(Env env, String lang, String content) {
        Map<String, Term> catalog = catalogs(env.reg);
        List<Term> terms = new ArrayList<>();
        if (content == null || content.isBlank()) {
            String want = lang == null ? null : lang.trim();
            for (Term t : loadCatalogs().values())
                if (want == null || want.equals(t.lang)) terms.add(t);
        } else {
            String target = lang == null || lang.isBlank() ? null : lang.trim();
            terms.addAll(parse(target, content));
        }
        for (Term t : terms) catalog.put(t.lang + "\u0000" + t.key(), t);
        return terms.size();
    }

    /** Exports catalog terms and inline record translations for one language. */
    public static Map<String, String> exportTerms(Env env, String lang) {
        String target = lang == null || lang.isBlank() ? activeLang(env) : lang.trim();
        Map<String, String> out = new LinkedHashMap<>();
        for (Term t : catalogs(env.reg).values())
            if (target.equals(t.lang)) out.put(t.key(), t.value);
        for (Model m : env.reg.models.values()) {
            boolean any = false;
            for (FieldDef f : m.fields.values())
                if (isTranslatable(f) && f.type != FieldType.SELECTION) any = true;
            if (!any) continue;
            for (int id : env.store.ids(m.name)) {
                Map<String, Object> row = env.store.get(m.name, id);
                if (row == null) continue;
                for (FieldDef f : m.fields.values()) {
                    if (!isTranslatable(f) || f.type == FieldType.SELECTION) continue;
                    Object map = row.get(f.name + TRANS_SUFFIX);
                    if (map instanceof Map<?, ?> tr && tr.get(target) != null)
                        out.put("model|" + m.name + "," + f.name + "#" + id + "|" + row.get(f.name),
                                String.valueOf(tr.get(target)));
                }
            }
        }
        return out;
    }

    /** Forces a catalog cache refresh for the current registry generation. */
    public static void reload(Registry reg) { CATALOGS.remove(reg); }

    private static Map<String, Term> catalogs(Registry reg) {
        Map<String, Term> cached = CATALOGS.get(reg);
        if (cached != null) return cached;
        Map<String, Term> out = loadCatalogs();
        CATALOGS.put(reg, out);
        return out;
    }

    private static Map<String, Term> loadCatalogs() {
        Map<String, Term> out = new LinkedHashMap<>();
        Path base = Path.of(System.getProperty("jodoo.addons", "addons"));
        if (!Files.isDirectory(base)) return out;
        try (var dirs = Files.list(base)) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                Path i18n = dir.resolve("i18n");
                if (!Files.isDirectory(i18n)) continue;
                try (var files = Files.list(i18n)) {
                    for (Path file : files.filter(Files::isRegularFile).toList()) {
                        String n = file.getFileName().toString();
                        if (!n.endsWith(".json") && !n.endsWith(".po")) continue;
                        String lang = n.substring(0, n.lastIndexOf('.'));
                        for (Term t : parse(lang, Files.readString(file, StandardCharsets.UTF_8)))
                            out.put(lang + "\u0000" + t.key(), t);
                    }
                }
            }
        } catch (IOException ignored) {
            // missing or unreadable addon catalogs are not fatal
        }
        return out;
    }

    private static Term lookup(Env env, String lang, String type, String name, int resId, String src) {
        Map<String, Term> catalog = catalogs(env.reg);
        Term t = catalog.get(lang + "\u0000" + type + "|" + name + "|" + src);
        if (t != null) return t;
        if ("model".equals(type)) {
            for (Map.Entry<String, Term> e : catalog.entrySet())
                if (e.getKey().startsWith(lang + "\u0000model|" + name + "#" + resId + "|")
                        || (resId == 0 && e.getKey().startsWith(lang + "\u0000model|" + name + "|")))
                    return e.getValue();
        }
        return null;
    }

    /** Parses a JSON catalog ({@code key: value}) or a .po file. */
    public static List<Term> parse(String lang, String content) {
        String s = content == null ? "" : content.trim();
        if (s.startsWith("{")) return parseJson(lang, s);
        return parsePo(lang, s);
    }

    @SuppressWarnings("unchecked")
    private static List<Term> parseJson(String lang, String content) {
        Map<String, Object> obj = Json.object(content);
        List<Term> out = new ArrayList<>();
        for (Map.Entry<String, Object> e : obj.entrySet()) {
            String value = null;
            String state = "translated";
            if (e.getValue() instanceof Map<?, ?> m) {
                Object v = m.get("value");
                value = v == null ? null : String.valueOf(v);
                if (m.get("state") != null) state = String.valueOf(m.get("state"));
            } else if (e.getValue() != null) {
                value = String.valueOf(e.getValue());
            }
            if (value == null) continue;
            Term t = termFromKey(lang, e.getKey(), value, state);
            if (t != null) out.add(t);
        }
        return out;
    }

    private static Term termFromKey(String lang, String key, String value, String state) {
        String type = "code", name = "_", src = key;
        int resId = 0;
        if (key.contains("|")) {
            String[] parts = key.split("\\|", 3);
            if (parts.length != 3) return null;
            type = parts[0];
            name = parts[1];
            src = parts[2];
            int hash = name.lastIndexOf('#');
            if ("model".equals(type) && hash > 0) {
                try { resId = Integer.parseInt(name.substring(hash + 1)); }
                catch (NumberFormatException ignored) { resId = 0; }
                name = name.substring(0, hash);
            }
        }
        return new Term(lang, type, name, resId, src, value, state);
    }

    private static List<Term> parsePo(String lang, String content) {
        List<Term> out = new ArrayList<>();
        String annotation = null, msgid = null, msgstr = null;
        boolean fuzzy = false;
        for (String raw : content.split("\\R")) {
            String line = raw.trim();
            if (line.startsWith("#.")) annotation = unquote(line.substring(2).trim());
            else if (line.startsWith("#,")) fuzzy = line.toLowerCase(Locale.ROOT).contains("fuzzy");
            else if (line.startsWith("#")) continue;
            else if (line.startsWith("msgid ")) { msgid = unquote(line.substring(6).trim()); msgstr = null; }
            else if (line.startsWith("msgstr ")) msgstr = unquote(line.substring(7).trim());
            else if (line.isEmpty() && msgid != null && msgstr != null) {
                emitPo(out, lang, annotation, msgid, msgstr, fuzzy);
                annotation = null; msgid = null; msgstr = null; fuzzy = false;
            }
        }
        emitPo(out, lang, annotation, msgid, msgstr, fuzzy);
        return out;
    }

    private static void emitPo(List<Term> out, String lang, String annotation,
                               String msgid, String msgstr, boolean fuzzy) {
        if (msgid == null || msgstr == null || msgid.isEmpty()) return;
        String key = annotation == null || annotation.isEmpty() ? msgid : annotation;
        Term t = termFromKey(lang, key, msgstr, fuzzy ? "fuzzy" : "translated");
        if (t != null) out.add(t);
    }

    private static String unquote(String s) {
        if (!s.startsWith("\"") || !s.endsWith("\"")) return s;
        String body = s.substring(1, s.length() - 1);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '\\' && i + 1 < body.length()) {
                char n = body.charAt(++i);
                out.append(switch (n) {
                    case 'n' -> '\n'; case 't' -> '\t'; case 'r' -> '\r';
                    default -> n;
                });
            } else out.append(c);
        }
        return out.toString();
    }
}
