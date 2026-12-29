package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;

import java.util.ArrayList;
import java.util.List;

public class ParitySearchable extends Record<ParitySearchable> {
    public static final String _name = "parity.searchable";
    public static final String _description = "Parity field search method model";
    public static final String[] _rec_names_search = {"name", "code"};
    public static final Field<String> name = fields.Char().required();
    public static final Field<Integer> amount = fields.Integer();
    public static final Field<String> tag = fields.Char();
    public static final Field<String> code = fields.Char().searchMethod("_search_code");
    public static final Field<Integer> doubled =
            fields.Integer().computeMethod("_compute_doubled", "amount").store(false)
                    .searchMethod("_search_doubled");
    public static final Field<String> label =
            fields.Char().computeMethod("_compute_label", "name", "tag").store(false);
    public static final Field<String> related_tag =
            fields.Char().related("tag").store(false);
    public static final Field<String> stored_related_tag =
            fields.Char().related("tag");

    public Integer _compute_doubled() {
        Integer value = get(amount);
        return value == null ? null : value * 2;
    }

    public String _compute_label() {
        return get(name) + "/" + get(tag);
    }

    public static List<Object> _search_code(Env env, String operator, Object value) {
        return List.of(List.of("tag", operator, value));
    }

    public static List<Object> _search_doubled(Env env, String operator, Object value) {
        return switch (operator) {
            case "=", "==", "!=", "<>", ">", ">=", "<", "<=" ->
                    List.of(List.of("amount", operator, half(value)));
            case "in", "not in" -> {
                List<Object> vals = new ArrayList<>();
                if (value instanceof List<?> list)
                    for (Object item : list) vals.add(half(item));
                yield List.of(List.of("amount", operator, vals));
            }
            default -> throw new IllegalArgumentException(
                    "unsupported operator for doubled search: " + operator);
        };
    }

    private static Object half(Object value) {
        if (!(value instanceof Number number))
            throw new IllegalArgumentException("doubled search requires a number: " + value);
        return number.doubleValue() / 2.0;
    }
}
