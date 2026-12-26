package jodoo.core.bdd;

import com.sun.net.httpserver.HttpServer;
import jodoo.core.http.RegistryPresets;
import jodoo.core.integration.Neutralization;
import jodoo.core.ir.IrDefs;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.message.DeliveryReceipt;
import jodoo.core.message.HttpGatewayChannel;
import jodoo.core.message.MailTransportRegistry;
import jodoo.core.message.MailboxEmailChannel;
import jodoo.core.message.MessageEnvelope;
import jodoo.core.message.MessageService;
import jodoo.core.message.SmtpEmailChannel;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static jodoo.core.test.Assert.*;

/** Loopback-only coverage for the R33 SMTP, POP3/IMAP mailbox and HTTP gateway adapters. */
public class MessageAdapterBddTest {
    private RegistryManager mgr;
    private Store store;
    private Env root;
    private MessageService messages;

    @Before
    public void setup() {
        Neutralization.setConfigOverride(null);
        mgr = RegistryPresets.withIrModels(Fixtures.baseModels());
        store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        ModuleManager modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        root = new Env(mgr.current(), store);
        messages = new MessageService(1, 0);
    }

    @After
    public void teardown() { Neutralization.setConfigOverride(null); }

    private static String sign(String body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return Base64.getEncoder().encodeToString(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    private static final class LoopbackSmtp implements AutoCloseable {
        final ServerSocket server;
        final AtomicInteger connections = new AtomicInteger();
        final List<String> commands = new ArrayList<>();
        final List<String> data = new ArrayList<>();
        Thread worker;

        LoopbackSmtp() throws Exception {
            server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        }

        int port() { return server.getLocalPort(); }

        void start() {
            worker = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    connections.incrementAndGet();
                    try (BufferedReader in = new BufferedReader(new InputStreamReader(
                                 socket.getInputStream(), StandardCharsets.UTF_8));
                         BufferedWriter out = new BufferedWriter(new OutputStreamWriter(
                                 socket.getOutputStream(), StandardCharsets.UTF_8))) {
                        out.write("220 localhost ESMTP\r\n"); out.flush();
                        String line;
                        while ((line = in.readLine()) != null) {
                            commands.add(line);
                            if (line.startsWith("EHLO")) out.write("250-localhost\r\n250 OK\r\n");
                            else if (line.startsWith("DATA")) {
                                out.write("354 End data with <CR><LF>.<CR><LF>\r\n");
                                out.flush();
                                String bodyLine;
                                while ((bodyLine = in.readLine()) != null && !bodyLine.equals("."))
                                    data.add(bodyLine);
                                out.write("250 Queued\r\n");
                            } else if (line.startsWith("QUIT")) {
                                out.write("221 Bye\r\n"); out.flush();
                                break;
                            } else out.write("250 OK\r\n");
                            out.flush();
                        }
                    }
                } catch (Exception ignored) { /* test server shutdown */ }
            });
            worker.setDaemon(true);
            worker.start();
        }

        @Override public void close() throws Exception { server.close(); }
    }

    @Test("Given opt-in SMTP email and HMAC-signed SMS/webhook channels pointed at loopback servers; when I send an email and an SMS and ingest a signed inbound webhook; then the loopback servers receive the exact payloads and the inbound router sees the normalized message and channel descriptors never expose credentials or headers")
    public void concreteAdaptersAgainstLoopback() throws Exception {
        AtomicInteger httpHits = new AtomicInteger();
        List<String> receivedBodies = new ArrayList<>();
        List<String> signatures = new ArrayList<>();
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/sms", ex -> {
            httpHits.incrementAndGet();
            receivedBodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            signatures.add(String.valueOf(ex.getRequestHeaders().getFirst("X-Jodoo-Signature")));
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        http.start();
        try (LoopbackSmtp smtp = new LoopbackSmtp()) {
            smtp.start();
            String smsSecret = "sms-signing-secret";
            SmtpEmailChannel email = new SmtpEmailChannel("mail_loop", "127.0.0.1",
                    smtp.port(), "sender@example.com", null, null, false, 2000);
            HttpGatewayChannel sms = new HttpGatewayChannel("sms_loop", "sms",
                    "http://127.0.0.1:" + http.getAddress().getPort() + "/sms",
                    smsSecret, "to={to}: {body}", Map.of("X-Gateway-Key", "private-header"), 2000);
            messages.register(email);
            messages.register(sms);
            List<MessageEnvelope> routed = new ArrayList<>();
            messages.addRouter((env, envelope) -> routed.add(envelope));

            MessageEnvelope out = MessageEnvelope.outbound("n-1", "mail_loop",
                    List.of("ops@example.com"), "Alert", "Line 1\n.Dot line", "idem-1");
            List<DeliveryReceipt> sent = messages.send(root, out, List.of("mail_loop", "sms_loop"));
            eq(sent.size(), 2);
            eq(sent.get(0).detail(), sent.get(0).status(), DeliveryReceipt.Status.SENT);
            eq(sent.get(1).status(), DeliveryReceipt.Status.SENT);
            eq(smtp.connections.get(), 1);
            isTrue(smtp.commands.contains("RCPT TO:<ops@example.com>"), String.valueOf(smtp.commands));
            isTrue(smtp.data.contains("..Dot line"), String.valueOf(smtp.data));
            eq(httpHits.get(), 1);
            eq(receivedBodies.get(0), "to=ops@example.com: Line 1\n.Dot line");
            eq(signatures.get(0), sign(receivedBodies.get(0), smsSecret));

            String inbound = Json.stringify(Map.of("id", "in-1", "from", "+15550100",
                    "body", "Sensor alert", "idempotency_key", "idem-in-1"));
            DeliveryReceipt receipt = sms.ingestWebhook(root, messages, inbound,
                    sign(inbound, smsSecret));
            eq(receipt.status(), DeliveryReceipt.Status.RECEIVED);
            eq(routed.size(), 1);
            eq(routed.get(0).sender(), "+15550100");
            eq(routed.get(0).body(), "Sensor alert");
            throwsOf(IllegalArgumentException.class,
                    () -> sms.ingestWebhook(root, messages, inbound, "bad-signature"));

            String descriptors = String.valueOf(messages.describe());
            isFalse(descriptors.contains("sms-signing-secret") || descriptors.contains("private-header"));
            throwsOf(IllegalArgumentException.class, () -> new HttpGatewayChannel(
                    "bad", "sms", "http://127.0.0.1/sms", null, "{evil}", Map.of(), 1000));
        } finally { http.stop(0); }
    }

    @Test("Given opt-in SMTP email and HTTP gateway channels on a neutralized database; when I send or ingest through those adapters; then both fail before connecting and the loopback servers record zero requests")
    public void neutralizationStopsConcreteAdaptersBeforeConnect() throws Exception {
        AtomicInteger httpHits = new AtomicInteger();
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/sms", ex -> { httpHits.incrementAndGet(); ex.sendResponseHeaders(200, -1); ex.close(); });
        http.start();
        try (LoopbackSmtp smtp = new LoopbackSmtp()) {
            SmtpEmailChannel email = new SmtpEmailChannel("mail_loop", "127.0.0.1",
                    smtp.port(), "sender@example.com", null, null, false, 2000);
            HttpGatewayChannel sms = new HttpGatewayChannel("sms_loop", "sms",
                    "http://127.0.0.1:" + http.getAddress().getPort() + "/sms",
                    "secret", null, Map.of(), 2000);
            messages.register(email);
            messages.register(sms);
            Neutralization.setNeutralized(root, true, "admin");

            MessageEnvelope out = MessageEnvelope.outbound("n-1", "mail_loop",
                    List.of("ops@example.com"), "Alert", "Body", "idem-1");
            throwsOf(Neutralization.NeutralizedException.class,
                    () -> messages.send(root.sudo(), out, List.of("mail_loop", "sms_loop")));
            throwsOf(Neutralization.NeutralizedException.class,
                    () -> sms.ingestWebhook(root.sudo(), messages,
                            Json.stringify(Map.of("body", "hi")), "sig"));
            eq(smtp.connections.get(), 0);
            eq(httpHits.get(), 0);
        } finally { http.stop(0); }
    }

    /** Minimal loopback POP3/IMAP server with scripted mailbox messages. */
    private static final class LoopbackMailbox implements AutoCloseable {
        final ServerSocket server;
        final String protocol, raw;
        final List<String> commands = new ArrayList<>();
        final List<String> deletions = new ArrayList<>();
        final AtomicInteger connections = new AtomicInteger();
        Thread worker;

        LoopbackMailbox(String protocol, String raw) throws Exception {
            this.server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
            this.protocol = protocol;
            this.raw = raw;
        }

        int port() { return server.getLocalPort(); }

        void start() {
            worker = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    connections.incrementAndGet();
                    try (BufferedReader in = new BufferedReader(new InputStreamReader(
                                 socket.getInputStream(), StandardCharsets.UTF_8));
                         BufferedWriter out = new BufferedWriter(new OutputStreamWriter(
                                 socket.getOutputStream(), StandardCharsets.UTF_8))) {
                        reply(out, protocol.equals("pop3") ? "+OK loopback POP3" : "* OK loopback IMAP");
                        String line;
                        while ((line = in.readLine()) != null) {
                            commands.add(line);
                            if (protocol.equals("pop3")) {
                                if (line.startsWith("STAT")) reply(out, "+OK 1 " + raw.length());
                                else if (line.startsWith("RETR")) {
                                    reply(out, "+OK message follows");
                                    for (String part : raw.split("\r\n", -1)) {
                                        out.write((part.startsWith(".") ? "." : "") + part + "\r\n");
                                    }
                                    out.write(".\r\n");
                                    out.flush();
                                } else if (line.startsWith("DELE")) {
                                    deletions.add(line);
                                    reply(out, "+OK");
                                } else reply(out, "+OK");
                                if (line.startsWith("QUIT")) break;
                            } else {
                                String tag = line.substring(0, line.indexOf(' '));
                                if (line.contains("UID SEARCH")) {
                                    reply(out, "* SEARCH 1");
                                    reply(out, tag + " OK SEARCH completed");
                                } else if (line.contains("UID FETCH")) {
                                    reply(out, "* 1 FETCH (UID 1 BODY[] {" + raw.getBytes(StandardCharsets.UTF_8).length + "}");
                                    out.write(raw + ")\r\n");
                                    out.flush();
                                    reply(out, tag + " OK FETCH completed");
                                } else if (line.contains("UID STORE")) {
                                    deletions.add(line);
                                    reply(out, tag + " OK STORE completed");
                                } else reply(out, tag + " OK " + commandName(line));
                                if (line.contains("LOGOUT")) break;
                            }
                        }
                    }
                } catch (Exception ignored) { /* test server shutdown */ }
            });
            worker.setDaemon(true);
            worker.start();
        }

        private static String commandName(String line) {
            for (String name : List.of("LOGIN", "SELECT", "LOGOUT"))
                if (line.contains(name)) return name + " completed";
            return "completed";
        }

        private static void reply(BufferedWriter out, String text) throws Exception {
            out.write(text + "\r\n");
            out.flush();
        }

        @Override public void close() throws Exception { server.close(); }
    }

    private static String mailboxMessage(String id, String body) {
        return "From: Alice <alice@example.com>\r\n"
                + "Subject: Mailbox alert\r\n"
                + "Message-ID: <" + id + "@local>\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n\r\n" + body + "\r\n";
    }

    @Test("Given an ir.mail_server row with an SMTP host; when the transport registry loads it and sends; then the configured host and from address are used and credentials stay out of descriptors")
    public void smtpHostRecordsDriveOutboundChannels() throws Exception {
        try (LoopbackSmtp smtp = new LoopbackSmtp()) {
            int id = root.create(IrDefs.IR_MAIL_SERVER, Map.of(
                    "name", "Primary SMTP", "smtp_host", "127.0.0.1",
                    "smtp_port", smtp.port(), "smtp_encryption", "none",
                    "email_from", "sender@example.com", "sequence", 5));
            root.create(IrDefs.IR_MAIL_SERVER, Map.of(
                    "name", "Disabled SMTP", "smtp_host", "127.0.0.1",
                    "email_from", "disabled@example.com", "active", false));
            smtp.start();
            List<String> registered = MailTransportRegistry.register(root, messages);
            eq(registered, List.of("smtp." + id));
            List<Map<String, Object>> descriptors = messages.describe();
            eq(descriptors.get(0).get("host"), "127.0.0.1");
            eq(descriptors.get(0).get("port"), smtp.port());
            eq(descriptors.get(0).get("from"), "sender@example.com");
            eq(descriptors.get(0).get("tls"), false);

            MessageEnvelope out = MessageEnvelope.outbound("n-1", "smtp." + id,
                    List.of("ops@example.com"), "Alert", "Host body", "idem-host");
            eq(messages.send(root, out, null).get(0).status(), DeliveryReceipt.Status.SENT);
            isTrue(smtp.commands.contains("MAIL FROM:<sender@example.com>"),
                    String.valueOf(smtp.commands));
            isTrue(smtp.commands.contains("RCPT TO:<ops@example.com>"),
                    String.valueOf(smtp.commands));
            isTrue(smtp.data.contains("Host body"), String.valueOf(smtp.data));
        }
    }

    @Test("Given fetchmail.server rows for POP3 and IMAP mailboxes; when MessageService polls them; then inbound mail normalizes into deduplicated envelopes and descriptors expose no password")
    public void pop3AndImapMailboxesPollIntoEnvelopes() throws Exception {
        String raw = mailboxMessage("mail-1", "Please confirm");
        for (String protocol : List.of("pop3", "imap")) {
            try (LoopbackMailbox mailbox = new LoopbackMailbox(protocol, raw)) {
                String id = "mailbox_" + protocol;
                MailboxEmailChannel channel = new MailboxEmailChannel(id, protocol, "127.0.0.1",
                        mailbox.port(), "alice@example.com", "mailbox-secret", false, true,
                        protocol.equals("imap") ? "INBOX" : "", 2000);
                messages.register(channel);
                List<MessageEnvelope> routed = new ArrayList<>();
                messages.addRouter((env, envelope) -> routed.add(envelope));
                mailbox.start();
                eq(messages.receive(root, id, 10).size(), 1);
                eq(routed.size(), 1);
                eq(routed.get(0).sender(), "alice@example.com");
                eq(routed.get(0).subject(), "Mailbox alert");
                eq(routed.get(0).body(), "Please confirm");
                eq(routed.get(0).metadata().get("mailbox_uid"), "1");
                eq(routed.get(0).metadata().get("message_id"), "mail-1@local");
                eq(routed.get(0).idempotencyKey(), "mailbox:" + id + ":mail-1@local");
                isTrue(mailbox.commands.stream().anyMatch(c -> c.contains("alice@example.com")),
                        protocol + " must authenticate");
                isTrue(mailbox.deletions.isEmpty(), "keep=true must not delete or mark seen");
                isFalse(String.valueOf(messages.describe()).contains("mailbox-secret"));
                eq(messages.describe().get(0).get("protocol"), protocol);
            }
        }
    }

    @Test("Given fetchmail.server rows registered from records; when the mailbox is polled on a neutralized database or with a config override; then no socket is opened")
    public void fetchmailRecordsRespectNeutralization() throws Exception {
        String raw = mailboxMessage("mail-2", "Inbound body");
        try (LoopbackMailbox mailbox = new LoopbackMailbox("imap", raw)) {
            int id = root.create(IrDefs.FETCHMAIL_SERVER, Map.of(
                    "name", "Loopback IMAP", "type", "imap", "server", "127.0.0.1",
                    "port", mailbox.port(), "is_ssl", false, "user", "alice@example.com",
                    "password", "mailbox-secret", "mailbox", "INBOX", "keep", false));
            eq(MailTransportRegistry.register(root, messages), List.of("fetchmail." + id));
            eq(messages.describe().get(0).get("port"), mailbox.port());
            isFalse(String.valueOf(messages.describe()).contains("mailbox-secret"));
            mailbox.start();
            Neutralization.setNeutralized(root, true, "admin");
            throwsOf(Neutralization.NeutralizedException.class,
                    () -> messages.receive(root.sudo(), "fetchmail." + id, 10));
            Neutralization.setNeutralized(root, false, "admin");
            Neutralization.setConfigOverride(true);
            throwsOf(Neutralization.NeutralizedException.class,
                    () -> messages.receive(root.sudo(), "fetchmail." + id, 10));
            isTrue(mailbox.connections.get() == 0, "poll must fail before connecting");
            Neutralization.setConfigOverride(null);
            eq(messages.receive(root, "fetchmail." + id, 10).size(), 1);
            isTrue(mailbox.deletions.stream().anyMatch(c -> c.contains("UID STORE")),
                    "keep=false must mark the message seen");
            throwsOf(IllegalArgumentException.class,
                    () -> new MailboxEmailChannel("bad", "smtp", "127.0.0.1", 993,
                            "u", "p", true, true, "INBOX", 1000));
            throwsOf(IllegalArgumentException.class,
                    () -> new MailboxEmailChannel("bad", "imap", "mail.example.com", 993,
                            "u", "p", false, true, "INBOX", 1000));
        }
    }

    @Test("Given an ir.mail_server row with a masked smtp_pass and a registered SMTP channel; when a delivery succeeds and a hostile payload is rejected before sending; then descriptors, receipt details, delivery audits and normal reads never echo the password")
    public void smtpCredentialNeverLeaksThroughDeliveryPaths() throws Exception {
        String secret = "smtp-secret-42";
        try (LoopbackSmtp smtp = new LoopbackSmtp()) {
            int id = root.create(IrDefs.IR_MAIL_SERVER, Map.of(
                    "name", "Primary SMTP", "smtp_host", "127.0.0.1",
                    "smtp_port", smtp.port(), "smtp_encryption", "none",
                    "email_from", "sender@example.com", "smtp_pass", secret, "sequence", 5));
            smtp.start();
            eq(MailTransportRegistry.register(root, messages), List.of("smtp." + id));
            MessageEnvelope out = MessageEnvelope.outbound("n-secret-1", "smtp." + id,
                    List.of("ops@example.com"), "Alert", "Body", "idem-secret-1");
            eq(messages.send(root, out, null).get(0).status(), DeliveryReceipt.Status.SENT);
            MessageEnvelope hostile = MessageEnvelope.outbound("n-secret-2", "smtp." + id,
                    List.of("attacker; DROP TABLE"), "Alert", "Body", "idem-secret-2");
            DeliveryReceipt failed = messages.send(root, hostile, null).get(0);
            eq(failed.status(), DeliveryReceipt.Status.FAILED);
            isFalse(failed.detail().contains(secret), failed.detail());

            isFalse(String.valueOf(messages.describe()).contains(secret));
            isFalse(String.valueOf(messages.receipts()).contains(secret));
            List<Integer> audits = store.ids(IrDefs.IR_MESSAGE_DELIVERY);
            isFalse(audits.isEmpty());
            isFalse(String.valueOf(root.read(IrDefs.IR_MESSAGE_DELIVERY, audits, List.of()))
                    .contains(secret));
            Env reader = new Env(mgr.current(), store, 7, null);
            eq(reader.read(IrDefs.IR_MAIL_SERVER, id, "smtp_pass"), "******");
            isFalse(String.valueOf(reader.searchRead(IrDefs.IR_MAIL_SERVER,
                    jodoo.core.orm.Query.of(), List.of())).contains(secret));
            eq(root.readRaw(IrDefs.IR_MAIL_SERVER, id, "smtp_pass"), secret);
        }
    }
}
