package jodoo.addons.hr.models;

import jodoo.core.module.AddonCode;
import jodoo.core.orm.Record;

import java.util.List;

/** Compiled Java entry point for the {@code hr} addon; models are JDM model classes. */
public final class HrModels implements AddonCode {
    @Override
    public String addon() { return "hr"; }

    @Override
    public List<Class<? extends Record<?>>> modelClasses() {
        return classes();
    }

    public static List<Class<? extends Record<?>>> classes() {
        return List.of(HrOrgUnit.class, HrEmployee.class, HrOrgAssignment.class);
    }

    static int firstId(List<Integer> ids) {
        return ids == null || ids.isEmpty() ? 0 : ids.get(0);
    }

    static int intArg(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        if (raw == null) return 0;
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static String strArg(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }
}
