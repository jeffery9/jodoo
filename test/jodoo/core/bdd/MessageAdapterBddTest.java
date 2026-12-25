package jodoo.core.bdd;

import com.sun.net.httpserver.HttpServer;
import jodoo.core.http.RegistryPresets;
import jodoo.core.integration.Neutralization;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.message.DeliveryReceipt;
import jodoo.core.message.HttpGatewayChannel;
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

/** Loopback-only coverage for the R33 concrete SMTP and HTTP gateway adapters. */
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
}
