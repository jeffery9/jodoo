package jodoo.addons.mail.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Persistent inbound message state machine row declared through the JDM API. */
public class MailInboundMessage extends Record<MailInboundMessage> {
    public static final String _name = MailDefs.INBOUND;
    public static final String _rec_name = "envelope_id";

    public static final Field<String> envelope_id = fields.Char().required();
    public static final Field<String> idempotency_key = fields.Char().required();
    public static final Field<String> channel = fields.Char().required();
    public static final Field<String> sender = fields.Char();
    public static final Field<String> recipients = fields.Text();
    public static final Field<String> subject = fields.Char();
    public static final Field<String> body = fields.Text();
    public static final Field<String> metadata = fields.Text();
    public static final Field<String> correlation_id = fields.Char();
    public static final Field<String> state = fields
            .Selection("received", "verified", "routed", "dead_letter")
            .required().defaultValue("received");
    public static final Field<String> reason = fields.Char();
    public static final Field<String> route_model = fields.Char();
    public static final Field<Integer> route_res_id = fields.Integer();
    public static final Field<Integer> retry_count = fields.Integer().defaultValue(0);
}
