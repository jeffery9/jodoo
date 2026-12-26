package jodoo.core.message;

import jodoo.core.integration.Neutralization;
import jodoo.core.orm.Env;

import javax.net.ssl.SSLSocketFactory;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * R33 opt-in pure-JDK POP3/IMAP mailbox channel for inbound email. The channel
 * never sends, opens no socket until {@link #receive} is called, and passes the
 * shared neutralization choke point before connecting. Authentication is only
 * permitted over TLS, matching {@link SmtpEmailChannel}.
 */
public final class MailboxEmailChannel implements MessageChannel {
    public static final String BOUNDARY = "message.mailbox";
    private static final int MAX_LINES = 20_000;
    private static final int MAX_MESSAGE_BYTES = 128 * 1024;
    private static final Pattern ADDRESS =
            Pattern.compile("[^\\r\\n<>\\s]+@[^\\r\\n<>\\s]+\\.[^\\r\\n<>\\s]+");
    private static final Pattern LITERAL = Pattern.compile("\\{([0-9]{1,9})\\}\\s*$");
    private static final Pattern MAILBOX_NAME = Pattern.compile("[A-Za-z0-9_./ -]{1,128}");
    private static final Pattern CREDENTIAL = Pattern.compile("[^\\s\"{}()\\\\]{1,256}");
    private static final Pattern TAG_OK = Pattern.compile("A[0-9]+ OK .*");

    private final String id, protocol, host, mailbox, username, password;
    private final int port, timeoutMillis;
    private final boolean ssl, keep;

    public MailboxEmailChannel(String id, String protocol, String host, int port,
                               String username, String password, boolean ssl, boolean keep,
                               String mailbox, int timeoutMillis) {
        if (id == null || id.isBlank() || host == null || host.isBlank())
            throw new IllegalArgumentException("mailbox channel id and host are required");
        if (protocol == null || !(protocol.equals("pop3") || protocol.equals("imap")))
            throw new IllegalArgumentException("mailbox protocol must be pop3 or imap");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("invalid mailbox port");
        if (username == null || username.isBlank())
            throw new IllegalArgumentException("mailbox user is required");
        boolean loopback = host.equals("127.0.0.1") || host.equals("localhost") || host.equals("::1");
        if (!ssl && !loopback)
            throw new IllegalArgumentException("mailbox authentication requires TLS");
        if (password == null || password.isBlank())
            throw new IllegalArgumentException("mailbox password is required");
        if (!CREDENTIAL.matcher(username).matches() || !CREDENTIAL.matcher(password).matches())
            throw new IllegalArgumentException("mailbox credentials contain unsafe characters");
        String folder = mailbox == null || mailbox.isBlank() ? "INBOX" : mailbox.trim();
        if (!MAILBOX_NAME.matcher(folder).matches())
            throw new IllegalArgumentException("invalid mailbox name: " + folder);
        this.id = id;
        this.protocol = protocol;
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
        this.ssl = ssl;
        this.keep = keep;
        this.mailbox = folder;
        this.timeoutMillis = Math.max(100, Math.min(10_000, timeoutMillis));
    }

    @Override public String id() { return id; }
    @Override public String kind() { return "email"; }

    @Override
    public DeliveryReceipt send(Env env, MessageEnvelope envelope) {
        throw new IllegalArgumentException("mailbox channel is inbound-only: " + id);
    }

    @Override
    public List<MessageEnvelope> receive(Env env, int limit) throws Exception {
        Neutralization.assertInboundAllowed(env, BOUNDARY);
        Neutralization.assertInboundAllowedConfig(BOUNDARY);
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("invalid receive limit");
        try (Socket socket = ssl
                ? SSLSocketFactory.getDefault().createSocket()
                : new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMillis);
            socket.setSoTimeout(timeoutMillis);
            try (BufferedReader in = new BufferedReader(new InputStreamReader(
                         socket.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter out = new BufferedWriter(new OutputStreamWriter(
                         socket.getOutputStream(), StandardCharsets.UTF_8))) {
                return "pop3".equals(protocol)
                        ? pop3(in, out, limit) : imap(in, out, limit);
            }
        }
    }

    @Override
    public Map<String, Object> describe() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("kind", kind());
        out.put("healthy", true);
        out.put("protocol", protocol);
        out.put("host", host);
        out.put("port", port);
        out.put("mailbox", protocol.equals("imap") ? mailbox : "");
        out.put("user", username);
        out.put("tls", ssl);
        out.put("direction", "inbound");
        return out;
    }

    private List<MessageEnvelope> pop3(BufferedReader in, BufferedWriter out, int limit)
            throws Exception {
        ok(in);
        pop3Command(out, in, "USER " + username);
        pop3Command(out, in, "PASS " + password);
        String stat = pop3Command(out, in, "STAT");
        int count = 0;
        try { count = Integer.parseInt(stat.trim().split("\\s+")[0]); }
        catch (RuntimeException e) { throw new IllegalStateException("invalid POP3 STAT response"); }
        List<MessageEnvelope> messages = new ArrayList<>();
        for (int i = 1; i <= Math.min(count, limit); i++) {
            pop3Command(out, in, "RETR " + i);
            String raw = String.join("\r\n", readLines(in, ".", false));
            MessageEnvelope envelope = envelope(raw, String.valueOf(i));
            if (envelope != null) messages.add(envelope);
            if (!keep) pop3Command(out, in, "DELE " + i);
        }
        pop3Command(out, in, "QUIT");
        return List.copyOf(messages);
    }

    private List<MessageEnvelope> imap(BufferedReader in, BufferedWriter out, int limit)
            throws Exception {
        String greeting = in.readLine();
        if (greeting == null || !greeting.startsWith("* OK"))
            throw new IllegalStateException("invalid IMAP greeting");
        int tag = 0;
        imapCommand(out, in, "A" + (++tag) + " LOGIN " + astring(username) + " " + astring(password));
        imapCommand(out, in, "A" + (++tag) + " SELECT " + astring(mailbox));
        List<String> search = imapCommand(out, in, "A" + (++tag) + " UID SEARCH UNSEEN");
        List<String> uids = new ArrayList<>();
        for (String line : search) {
            if (!line.startsWith("* SEARCH")) continue;
            for (String part : line.substring("* SEARCH".length()).trim().split("\\s+"))
                if (part.matches("[0-9]{1,18}") && uids.size() < limit) uids.add(part);
        }
        List<MessageEnvelope> messages = new ArrayList<>();
        for (String uid : uids) {
            List<String> response = imapCommand(out, in,
                    "A" + (++tag) + " UID FETCH " + uid + " (BODY.PEEK[])");
            MessageEnvelope envelope = envelope(literal(response), uid);
            if (envelope != null) messages.add(envelope);
            if (!keep) imapCommand(out, in,
                    "A" + (++tag) + " UID STORE " + uid + " +FLAGS (\\Seen)");
        }
        imapCommand(out, in, "A" + (++tag) + " LOGOUT");
        return List.copyOf(messages);
    }

    /** Extracts the synchronising literal payload of one IMAP FETCH response. */
    private static String literal(List<String> lines) {
        int start = -1, size = 0;
        for (int i = 0; i < lines.size(); i++) {
            Matcher m = LITERAL.matcher(lines.get(i));
            if (!m.find()) continue;
            try { size = Integer.parseInt(m.group(1)); }
            catch (NumberFormatException e) { return ""; }
            start = i + 1;
            break;
        }
        if (start < 0 || size <= 0 || size > MAX_MESSAGE_BYTES) return "";
        StringBuilder out = new StringBuilder();
        int bytes = 0;
        for (int i = start; i < lines.size() && bytes < size; i++) {
            String line = lines.get(i);
            if (TAG_OK.matcher(line).matches() || line.equals(")")) break;
            out.append(line).append("\r\n");
            bytes += line.getBytes(StandardCharsets.UTF_8).length + 2;
        }
        return out.toString();
    }

    /** Normalizes one RFC 5322 message into a bounded inbound envelope. */
    private MessageEnvelope envelope(String raw, String uid) {
        if (raw == null || raw.isBlank()) return null;
        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
        int split = normalized.indexOf("\n\n");
        String headerBlock = split < 0 ? normalized : normalized.substring(0, split);
        String body = split < 0 ? "" : normalized.substring(split + 2);
        Map<String, String> headers = headers(headerBlock);
        String text = bounded(body.strip());
        if (text.isBlank()) return null;
        String messageId = headers.getOrDefault("message-id", "").replaceAll("[<>]", "").trim();
        if (messageId.length() > 512) messageId = messageId.substring(0, 512);
        String from = headers.getOrDefault("from", "");
        Matcher address = ADDRESS.matcher(from);
        String sender = address.find() ? address.group() : "unknown@invalid.local";
        String subject = headers.getOrDefault("subject", "");
        if (subject.length() > 1024) subject = subject.substring(0, 1024);
        String key = "mailbox:" + id + ":" + (messageId.isEmpty() ? uid : messageId);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("mailbox_uid", uid);
        metadata.put("message_id", messageId);
        metadata.put("mailbox", protocol.equals("imap") ? mailbox : "");
        metadata.put("to", header(headers, "to"));
        metadata.put("cc", header(headers, "cc"));
        metadata.put("delivered_to", header(headers, "delivered-to"));
        metadata.put("x_original_to", header(headers, "x-original-to"));
        metadata.put("in_reply_to", header(headers, "in-reply-to"));
        metadata.put("references", header(headers, "references"));
        return new MessageEnvelope(uid, MessageEnvelope.Direction.INBOUND, id, List.of(),
                sender, subject.isEmpty() ? null : subject, text, metadata, key, null);
    }

    /** Bounded RFC 5322 header value kept as untrusted metadata for inbound routing. */
    private static String header(Map<String, String> headers, String name) {
        String value = headers.getOrDefault(name, "");
        return value.length() > 4096 ? value.substring(0, 4096) : value;
    }

    private static Map<String, String> headers(String block) {
        Map<String, String> out = new LinkedHashMap<>();
        String last = null;
        for (String line : block.split("\n")) {
            if ((line.startsWith(" ") || line.startsWith("\t")) && last != null) {
                out.put(last, out.get(last) + " " + line.trim());
                continue;
            }
            int colon = line.indexOf(':');
            if (colon < 1) continue;
            last = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            if (out.putIfAbsent(last, line.substring(colon + 1).trim()) != null) last = null;
        }
        return out;
    }

    /** UTF-8 safe truncation to the envelope body limit. */
    private static String bounded(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= MessageEnvelope.MAX_BODY_BYTES) return text;
        int end = MessageEnvelope.MAX_BODY_BYTES;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) end--;
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    private static void ok(BufferedReader in) throws Exception {
        String line = in.readLine();
        if (line == null || !line.startsWith("+OK"))
            throw new IllegalStateException("invalid POP3 response: " + line);
    }

    private static String pop3Command(BufferedWriter out, BufferedReader in, String cmd)
            throws Exception {
        write(out, cmd);
        String line = in.readLine();
        if (line == null || !line.startsWith("+OK"))
            throw new IllegalStateException("POP3 command failed: " + cmd.split(" ", 2)[0]);
        return line.length() > 4 ? line.substring(4) : "";
    }

    private static List<String> imapCommand(BufferedWriter out, BufferedReader in, String cmd)
            throws Exception {
        write(out, cmd);
        String tag = cmd.substring(0, cmd.indexOf(' '));
        return readLines(in, tag, true);
    }

    private static List<String> readLines(BufferedReader in, String terminator, boolean imapTagged)
            throws Exception {
        List<String> lines = new ArrayList<>();
        String line;
        while ((line = in.readLine()) != null) {
            if (lines.size() >= MAX_LINES) throw new IllegalStateException("mailbox response too large");
            if (imapTagged) {
                if (line.startsWith(terminator + " OK")) return lines;
                if (line.startsWith(terminator + " NO") || line.startsWith(terminator + " BAD"))
                    throw new IllegalStateException("IMAP command failed: " + line);
            } else if (line.equals(terminator)) return lines;
            lines.add(!imapTagged && line.startsWith("..") ? line.substring(1) : line);
        }
        throw new IllegalStateException("mailbox response truncated");
    }

    private static void write(BufferedWriter out, String cmd) throws Exception {
        out.write(cmd);
        out.write("\r\n");
        out.flush();
    }

    /** Validated atoms need quoting only when a mailbox name contains a space. */
    private static String astring(String value) {
        return value.indexOf(' ') >= 0 ? "\"" + value + "\"" : value;
    }
}
