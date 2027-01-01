package jodoo.addons.hr.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;
import jodoo.core.res.ResourceCalendarService;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Employee record with resource calendar accessors declared through the JDM API. */
public class HrEmployee extends Record<HrEmployee> {
    public static final String _name = "hr.employee";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().required();
    public static final Field<String> employee_no = fields.Char().required();
    public static final Field<Integer> user_id = fields.Many2one("res.users")
            .ondelete(OnDelete.SET_NULL);
    public static final Field<Integer> unit_id = fields.Many2one(HrOrgUnit.class)
            .ondelete(OnDelete.SET_NULL);
    public static final Field<Integer> manager_id = fields.Many2one(HrEmployee.class)
            .ondelete(OnDelete.SET_NULL);
    public static final Field<String> job_title = fields.Char();
    public static final Field<Integer> resource_id = fields.Many2one(ResourceCalendarService.RESOURCE)
            .ondelete(OnDelete.SET_NULL);
    public static final Field<Integer> calendar_id = fields.Many2one(ResourceCalendarService.CALENDAR)
            .ondelete(OnDelete.SET_NULL);
    public static final Field<Boolean> active = fields.Boolean().defaultValue(true);

    public int action_transfer(Object targetUnitId, Object role, Object reason) throws Exception {
        return HrOrgService.transfer(env(), firstId(), HrModels.intArg(targetUnitId),
                HrModels.strArg(role), HrModels.strArg(reason));
    }

    public boolean action_archive() throws Exception {
        return HrOrgService.archiveEmployee(env(), firstId());
    }

    public List<Map<String, Object>> get_working_intervals(String dateFrom, String dateTo)
            throws Exception {
        LocalDateTime start = ResourceCalendarService.parseUtc(dateFrom);
        LocalDateTime end = ResourceCalendarService.parseUtc(dateTo);
        List<Map<String, Object>> out = new ArrayList<>();
        for (ResourceCalendarService.Interval iv : ResourceCalendarService.workingIntervalsFor(
                env(), _name, firstId(), start, end)) out.add(iv.toMap());
        return out;
    }

    public double worked_hours(String dateFrom, String dateTo) throws Exception {
        LocalDateTime start = ResourceCalendarService.parseUtc(dateFrom);
        LocalDateTime end = ResourceCalendarService.parseUtc(dateTo);
        return ResourceCalendarService.workedHoursFor(env(), _name, firstId(), start, end);
    }

    public String schedule_end(String dateFrom, Object durationMinutes) throws Exception {
        LocalDateTime start = ResourceCalendarService.parseUtc(dateFrom);
        Object rawMinutes = durationMinutes;
        if (rawMinutes == null) throw new IllegalArgumentException("duration_minutes is required");
        long minutes = rawMinutes instanceof Number n ? n.longValue()
                : Long.parseLong(String.valueOf(rawMinutes).trim());
        return ResourceCalendarService.UTC_FORMAT.format(
                ResourceCalendarService.scheduleEndFor(env(), _name, firstId(), start, minutes));
    }

    private int firstId() {
        return HrModels.firstId(ids());
    }
}
