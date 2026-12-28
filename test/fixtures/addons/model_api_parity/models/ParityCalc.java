package jodoo.addons.model_api_parity.models;

import java.util.Map;
import jodoo.core.model.Field;
import jodoo.core.model.Kwargs;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;
import jodoo.core.orm.ModelSet;
import jodoo.core.orm.Record;

import java.util.ArrayList;
import java.util.List;

public class ParityCalc extends Record<ParityCalc> {
    public static final String _name = "parity.calc";
    public static final String _description = "Parity method adaptation model";
    public static final Field<String> name = fields.Char().required();
    public static final Field<String> code =
            fields.Char().defaultMethod("_default_code");
    public static final Field<Integer> amount =
            fields.Integer().defaultMethod("_default_amount");
    public static final Field<String> secret =
            fields.Char().groups("base.group_system");
    public static final Field<String> date_value = fields.Date();
    public static final Field<String> datetime_value = fields.DateTime();
    public static final Field<String> ref_value = fields.Reference();
    public static final Field<String> priority = fields.Priority();
    public static final Field<Object> properties = fields.Properties();
    public static final Field<String> note =
            fields.Char().computeMethod("_compute_note", "name");

    public static String _default_code(Env env) {
        return "METHOD";
    }

    public static Integer _default_amount(Env env) {
        return 7;
    }

    public String _compute_note() {
        return "note:" + get(name);
    }

    public static String echo_numeric(Env env, int i, Integer boxed, long l, Long lbox,
                                      double d, Double dbox, boolean b, Boolean bbox) {
        return i + "|" + boxed + "|" + l + "|" + lbox + "|" + d + "|" + dbox
                + "|" + b + "|" + bbox;
    }

    public static String echo_values(Env env, String s, List<?> list,
                                     Map<String, Object> map, Object any) {
        return (s == null ? "null" : s) + "|"
                + (list == null ? "null" : list.size()) + "|"
                + (map == null ? "null" : map.get("k")) + "|" + any;
    }

    public String partner_count(ParityPartner partners) {
        return partners == null ? "null" : String.valueOf(partners.count());
    }

    public String partner_names(List<?> unused, ParityPartner partners) {
        return unused.size() + ":" + (partners == null ? "null" : join(partners));
    }

    public String partner_set_label(ModelSet<ParityPartner> partnerSet) {
        return partnerSet == null ? "null"
                : partnerSet.modelName() + ":" + partnerSet.modelClass().getSimpleName();
    }

    public String tagged_args(String prefix, @Kwargs Map<String, Object> kw) {
        return prefix + ":" + (kw == null ? "null"
                : kw.get("suffix") + "/" + kw.get("n"));
    }

    public static String model_kwargs(Env env, String prefix, @Kwargs Map<String, Object> kw) {
        return "M:" + prefix + ":" + (kw == null ? "null" : kw.get("suffix"));
    }

    public String plain_args(String s) {
        return "plain:" + s;
    }

    private static String join(ParityPartner partners) {
        List<String> names = new ArrayList<>();
        for (ParityPartner p : partners) names.add(p.get(ParityPartner.name));
        return String.join(",", names);
    }
}
