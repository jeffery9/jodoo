package jodoo.core.message;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;

import java.util.List;

/** R41 declarative webhook endpoint and delivery audit records, backed by {@code Env}. */
public final class WebhookDefs {
    public static final String ENDPOINT = "webhook.endpoint";
    public static final String DELIVERY = "webhook.delivery";

    private WebhookDefs() {}

    public static List<ModelDef> defs() { return List.of(endpoint(), delivery()); }

    private static ModelDef endpoint() {
        return ModelDef.define("base", ENDPOINT)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("url", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("secret", FieldType.CHAR).mask("full")
                        .protect("encrypt", "webhook.secret").build())
                .field(FieldDef.of("event", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("model_name", FieldType.CHAR).build())
                .field(FieldDef.of("scope", FieldType.CHAR).build())
                .field(FieldDef.of("signature_id", FieldType.CHAR).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("max_attempts", FieldType.INTEGER).defaultValue(3).build())
                .field(FieldDef.of("backoff_millis", FieldType.INTEGER).defaultValue(0).build())
                .build();
    }

    private static ModelDef delivery() {
        return ModelDef.define("base", DELIVERY)
                .recName("idempotency_key")
                .field(FieldDef.of("endpoint_id", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("event", FieldType.CHAR).build())
                .field(FieldDef.of("status", FieldType.CHAR).build())
                .field(FieldDef.of("attempt", FieldType.INTEGER).defaultValue(1).build())
                .field(FieldDef.of("response_code", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("idempotency_key", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("signature_id", FieldType.CHAR).build())
                .field(FieldDef.of("timestamp", FieldType.DATETIME).build())
                .build();
    }
}
