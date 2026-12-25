package jodoo.core.iiot;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;

import java.util.ArrayList;
import java.util.List;

/**
 * R37 IIoT models declared through the ordinary Env/ORM pipeline so ACL,
 * record rules, undo/commit, R35 masking, R36 geometry and R14 precision all
 * apply uniformly. No external listener is started by these declarations.
 */
public final class IiotDefs {
    public static final String ASSET = "iiot.asset";
    public static final String DEVICE = "iiot.device";
    public static final String MEASURE = "iiot.measure";
    public static final String TELEMETRY = "iiot.telemetry";
    public static final String ALERT_RULE = "iiot.alert.rule";

    private IiotDefs() {}

    public static List<String> names() {
        return List.of(ASSET, DEVICE, MEASURE, TELEMETRY, ALERT_RULE);
    }

    public static List<ModelDef> defs() {
        List<ModelDef> out = new ArrayList<>();
        out.add(ModelDef.define("iiot", ASSET)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("code", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("location", FieldType.GEOMETRY)
                        .geometryType("POINT").build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build());
        out.add(ModelDef.define("iiot", DEVICE)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("code", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("asset_id", FieldType.MANY2ONE).comodel(ASSET).build())
                .field(FieldDef.of("protocol", FieldType.SELECTION)
                        .selection("scripted", "http", "mqtt", "modbus", "opcua")
                        .defaultValue("scripted").build())
                .field(FieldDef.of("token", FieldType.CHAR)
                        .mask("partial", "base.group_iiot_reveal").build())
                .field(FieldDef.of("last_seen", FieldType.DATETIME).build())
                .field(FieldDef.of("shadow", FieldType.JSON).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build());
        out.add(ModelDef.define("iiot", MEASURE)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("code", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("asset_id", FieldType.MANY2ONE).comodel(ASSET).build())
                .field(FieldDef.of("unit", FieldType.CHAR).defaultValue("").build())
                .field(FieldDef.of("scale", FieldType.FLOAT).defaultValue(1.0).build())
                .field(FieldDef.of("decimal_places", FieldType.INTEGER).defaultValue(2).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build());
        out.add(ModelDef.define("iiot", TELEMETRY)
                .field(FieldDef.of("device_id", FieldType.MANY2ONE)
                        .comodel(DEVICE).required(true).ondelete("cascade").build())
                .field(FieldDef.of("measure_id", FieldType.MANY2ONE)
                        .comodel(MEASURE).required(true).ondelete("cascade").build())
                .field(FieldDef.of("ts", FieldType.DATETIME).required(true).build())
                .field(FieldDef.of("bucket", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("value", FieldType.FLOAT).required(true).build())
                .field(FieldDef.of("quality", FieldType.SELECTION)
                        .selection("good", "bad", "aggregated").defaultValue("good").build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build());
        out.add(ModelDef.define("iiot", ALERT_RULE)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("device_id", FieldType.MANY2ONE).comodel(DEVICE).build())
                .field(FieldDef.of("measure_id", FieldType.MANY2ONE).comodel(MEASURE).build())
                .field(FieldDef.of("operator", FieldType.SELECTION)
                        .selection("gt", "ge", "lt", "le").defaultValue("gt").build())
                .field(FieldDef.of("threshold", FieldType.FLOAT).required(true).build())
                .field(FieldDef.of("channel_ids", FieldType.TEXT).build())
                .field(FieldDef.of("user_ids", FieldType.TEXT).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build());
        return out;
    }
}
