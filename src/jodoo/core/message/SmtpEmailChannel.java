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
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * R33 opt-in pure-JDK SMTP email channel. No connection is opened until
 * {@link #send} is called, and every send passes the shared neutralization
 * choke point first. AUTH PLAIN is permitted only over TLS.
 */
public final class SmtpEmailChannel implements MessageChannel {
    private static final Pattern ADDRESS = Pattern.compile("[^\\r\\n<>\\s]+@[^\\r\\n<>\\s]+\\.[^\\r\\n<>\\s]+");
    private final String id, host, from, username, password;
    private final int port, timeoutMillis;
    private final boolean ssl;

    public SmtpEmailChannel(String id, String host, int port, String from,
                            String username, String password, boolean ssl, int timeoutMillis) {
        if (id == null || id.isBlank() || host == null || host.isBlank())
            throw new IllegalArgumentException("smtp channel id and host are required");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("invalid smtp port");
        if (from == null || !ADDRESS.matcher(from).matches())
            throw new IllegalArgumentException("invalid smtp from address");
        if (username != null && !username.isBlank() && (!ssl || password == null))
            throw new IllegalArgumentException("SMTP authentication requires TLS");
        this.id = id;
        this.host = host;
        this.port = port;
        this.from = from;
        this.username = username;
        this.password = password;
        this.ssl = ssl;
        this.timeoutMillis = Math.max(100, Math.min(10_000, timeoutMillis));
    }

    @Override public String id() { return id; }
    @Override public String kind() { return "email"; }

    @Override
    public DeliveryReceipt send(Env env, MessageEnvelope envelope) throws Exception {
        Neutralization.assertEgressAllowed(env, "message.email");
        Neutralization.assertEgressAllowedConfig("message.email");
        List<String> recipients = new ArrayList<>();
        for (String to : envelope.recipients()) {
            if (!ADDRESS.matcher(to).matches())
                throw new IllegalArgumentException("invalid smtp recipient: " + to);
            recipients.add(to);
        }
        String subject = sanitizeLine(envelope.subject() == null ? "" : envelope.subject());
        String body = envelope.body().replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder wire = new StringBuilder();
        wire.append("From: ").append(from).append("\r\n");
        wire.append("To: ").append(String.join(", ", recipients)).append("\r\n");
        wire.append("Subject: ").append(subject).append("\r\n");
        wire.append("MIME-Version: 1.0\r\n");
        wire.append("Content-Type: text/plain; charset=utf-8\r\n\r\n");
        for (String line : body.split("\n", -1)) {
            String safe = line.startsWith(".") ? "." + line : line;
            wire.append(dotStuff(safe)).append("\r\n");
        }
        wire.append(".\r\n");

        try (Socket socket = ssl
                ? SSLSocketFactory.getDefault().createSocket()
                : new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMillis);
            socket.setSoTimeout(timeoutMillis);
            try (BufferedReader in = new BufferedReader(new InputStreamReader(
                         socket.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter out = new BufferedWriter(new OutputStreamWriter(
                         socket.getOutputStream(), StandardCharsets.UTF_8))) {
                expect(in, 220);
                command(out, in, "EHLO localhost", 250);
                if (username != null && !username.isBlank()) {
                    String token = Base64.getEncoder().encodeToString(
                            ("\0" + username + "\0" + password).getBytes(StandardCharsets.UTF_8));
                    command(out, in, "AUTH PLAIN " + token, 235);
                }
                command(out, in, "MAIL FROM:<" + from + ">", 250);
                for (String to : recipients) command(out, in, "RCPT TO:<" + to + ">", 250);
                command(out, in, "DATA", 354);
                out.write(wire.toString());
                out.flush();
                expect(in, 250);
                command(out, in, "QUIT", 221);
            }
        }
        return new DeliveryReceipt(envelope.id(), id, DeliveryReceipt.Status.SENT, "",
                envelope.idempotencyKey(), null);
    }

    @Override
    public Map<String, Object> describe() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("kind", kind());
        out.put("healthy", true);
        out.put("host", host);
        out.put("port", port);
        out.put("from", from);
        out.put("tls", ssl);
        return out;
    }

    private static String sanitizeLine(String s) {
        String cleaned = s.replace("\r", " ").replace('\n', ' ');
        return cleaned.length() > 998 ? cleaned.substring(0, 998) : cleaned;
    }

    /** Wraps lines longer than 998 octets per RFC 5321 without splitting UTF-8 code points. */
    private static String dotStuff(String line) {
        byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= 998) return line;
        StringBuilder out = new StringBuilder();
        int start = 0;
        while (start < bytes.length) {
            int end = Math.min(bytes.length, start + 900);
            while (end < bytes.length && (bytes[end] & 0xC0) == 0x80) end--;
            if (end == start) end = Math.min(bytes.length, start + 998);
            out.append(new String(bytes, start, end - start, StandardCharsets.UTF_8)).append("\r\n");
            start = end;
        }
        return out.toString();
    }

    private static void command(BufferedWriter out, BufferedReader in, String cmd, int expected)
            throws Exception {
        out.write(cmd);
        out.write("\r\n");
        out.flush();
        expect(in, expected);
    }

    private static void expect(BufferedReader in, int expected) throws Exception {
        String line = in.readLine();
        if (line == null || line.length() < 3)
            throw new IllegalStateException("SMTP response truncated");
        int code;
        try { code = Integer.parseInt(line.substring(0, 3)); }
        catch (NumberFormatException e) {
            throw new IllegalStateException("invalid SMTP response: " + line);
        }
        while (line.length() > 3 && line.charAt(3) == '-') {
            line = in.readLine();
            if (line == null || line.length() < 3)
                throw new IllegalStateException("SMTP multiline response truncated");
        }
        if (code != expected)
            throw new IllegalStateException("SMTP expected " + expected + " got " + code);
    }
}
