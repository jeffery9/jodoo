package jodoo.core.message;

import jodoo.core.ir.IrDefs;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Registers Odoo-style mail transports with the R33 channel registry. Outgoing
 * {@code ir.mail_server} rows become SMTP-host channels; incoming
 * {@code fetchmail.server} rows become POP3/IMAP mailbox channels. Credentials
 * are read through {@code Env.readRaw} because those fields are masked on normal
 * reads, and never appear in {@link MessageService#describe()}.
 */
public final class MailTransportRegistry {
    public static final int TIMEOUT_MILLIS = 5000;
    private static final int MAX_SERVERS = 64;

    private MailTransportRegistry() {}

    /** Returns the ids of the newly registered channels in record order. */
    public static List<String> register(Env env, MessageService messages) throws Exception {
        if (env == null || messages == null)
            throw new IllegalArgumentException("env and message service are required");
        Env root = env.sudo();
        List<String> out = new ArrayList<>();
        if (root.reg.model(IrDefs.IR_MAIL_SERVER) != null) {
            List<Map<String, Object>> rows = root.searchRead(IrDefs.IR_MAIL_SERVER,
                    Query.of().order("sequence"), List.of());
            if (rows.size() > MAX_SERVERS)
                throw new IllegalArgumentException("too many ir.mail_server rows");
            for (Map<String, Object> row : rows) {
                int id = intOf(row.get("id"), -1);
                boolean ssl = "ssl".equals(str(row.get("smtp_encryption")));
                String user = str(root.readRaw(IrDefs.IR_MAIL_SERVER, id, "smtp_user"));
                String pass = str(root.readRaw(IrDefs.IR_MAIL_SERVER, id, "smtp_pass"));
                int port = intOf(row.get("smtp_port"), ssl ? 465 : 25);
                SmtpEmailChannel channel = new SmtpEmailChannel("smtp." + id,
                        str(row.get("smtp_host")), port, str(row.get("email_from")),
                        user.isEmpty() ? null : user, pass.isEmpty() ? null : pass,
                        ssl, TIMEOUT_MILLIS);
                messages.register(channel);
                out.add(channel.id());
            }
        }
        if (root.reg.model(IrDefs.FETCHMAIL_SERVER) != null) {
            List<Map<String, Object>> rows = root.searchRead(IrDefs.FETCHMAIL_SERVER,
                    Query.of().order("id"), List.of());
            if (rows.size() > MAX_SERVERS)
                throw new IllegalArgumentException("too many fetchmail.server rows");
            for (Map<String, Object> row : rows) {
                int id = intOf(row.get("id"), -1);
                String type = str(row.get("type"));
                boolean ssl = boolOf(row.get("is_ssl"), true);
                int port = intOf(row.get("port"),
                        ssl ? ("imap".equals(type) ? 993 : 995) : ("imap".equals(type) ? 143 : 110));
                MailboxEmailChannel channel = new MailboxEmailChannel("fetchmail." + id,
                        type, str(row.get("server")), port,
                        str(row.get("user")),
                        str(root.readRaw(IrDefs.FETCHMAIL_SERVER, id, "password")),
                        ssl, boolOf(row.get("keep"), true),
                        str(row.get("mailbox")), TIMEOUT_MILLIS);
                messages.register(channel);
                out.add(channel.id());
            }
        }
        return List.copyOf(out);
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static int intOf(Object value, int fallback) {
        if (value instanceof Number n) return n.intValue();
        try { return value == null ? fallback : Integer.parseInt(String.valueOf(value)); }
        catch (NumberFormatException e) { return fallback; }
    }

    private static boolean boolOf(Object value, boolean fallback) {
        if (value == null) return fallback;
        if (value instanceof Boolean b) return b;
        return Boolean.parseBoolean(String.valueOf(value));
    }
}
