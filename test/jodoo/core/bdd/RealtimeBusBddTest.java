package jodoo.core.bdd;

import jodoo.addons.mail.models.MailDefs;
import jodoo.addons.mail.models.MailTrackHook;
import jodoo.core.bus.BusDefs;
import jodoo.core.bus.BusService;
import jodoo.core.bus.BusSignal;
import jodoo.core.config.ServerConfig;
import jodoo.core.http.JodooServer;
import jodoo.core.http.PasswordHasher;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.res.ResDefs;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios for R30 realtime bus: bus.bus, channel auth, long-polling and RFC 6455. */
public class RealtimeBusBddTest {
    private static final String SECRET = "s3cret-pass";

    private static final class Runtime {
        final RegistryManager mgr;
        final Store store;
        final Env root;
        final BusService bus;
        final int company, group;

        Runtime() throws Exception {
            mgr = RegistryPresets.withResModels(List.of());
            for (ModelDef d : BusDefs.defs()) mgr.addModel(d);
            store = new MemoryStore();
            new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
            root = new Env(mgr.current(), store);
            bus = new BusService(mgr.current(), store);
            company = BddSupport.resCompany(root, "Alpha", BddSupport.resCurrency(root, "USD", "$"));
            group = BddSupport.resGroup(root, "Internal User", null);
            int admin = BddSupport.resUser(root, "rootadmin", "rootadmin", company, List.of(group));
            root.write(ResDefs.RES_USERS, List.of(admin),
                    Map.of("password", PasswordHasher.hash(SECRET)));
        }

        int user(String login) throws Exception {
            int partner = root.create(ResDefs.RES_PARTNER, Map.of("name", login));
            int uid = BddSupport.resUser(root, login, login, company, List.of(group));
            root.write(ResDefs.RES_USERS, List.of(uid), Map.of(
                    "partner_id", partner, "password", PasswordHasher.hash(SECRET)));
            return uid;
        }
    }

    private static String authCookie(JodooServer server, String login) throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        String body = Json.stringify(Map.of("params", Map.of("login", login, "password", SECRET)));
        HttpResponse<String> res = client.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + server.port() + "/web/session/authenticate"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        eq(res.statusCode(), 200);
        String setCookie = res.headers().firstValue("Set-Cookie").orElse("");
        isTrue(setCookie.contains("session_id="));
        return setCookie.substring(0, setCookie.indexOf(';'));
    }

    @Test("Given a bus service with res users and partners registered; when I send messages; then poll honors channels, last and limit")
    public void busBusMessageFormattingAndPoll() throws Exception {
        Runtime r = new Runtime();
        int alice = r.user("alice");
        Env user = new Env(r.mgr.current(), r.store, alice);
        BusService.BusMessage m1 = r.bus.sendMessage(user, "database", "{\"kind\":\"reload\"}");
        BusService.BusMessage m2 = r.bus.sendMessage(user, BusService.userChannel(alice), "hello");
        BusService.BusMessage m3 = r.bus.sendMessage(user, BusService.userChannel(alice), "world");
        eq(m1.channel(), "database");
        eq(m2.channel(), BusService.userChannel(alice));
        eq(r.store.ids(BusDefs.BUS).size(), 3);
        List<BusService.BusMessage> poll = r.bus.poll(user,
                List.of("database", BusService.userChannel(alice)), 0, 10);
        eq(poll.size(), 3);
        eq(poll.get(0).id(), m1.id());
        eq(poll.get(2).message(), "world");
        eq(r.bus.poll(user, List.of(BusService.userChannel(alice)), m2.id(), 10).size(), 1);
        eq(r.bus.poll(user, List.of(BusService.userChannel(alice)), 0, 1).size(), 1);
    }

    @Test("Given two users; when a user accesses another user or partner channel; then authorization denies it")
    public void channelAuthorizationDeniesCrossUserAndCrossPartner() throws Exception {
        Runtime r = new Runtime();
        int alice = r.user("alice");
        int bob = r.user("bob");
        int alicePartner = ((Number) r.root.read(ResDefs.RES_USERS, alice, "partner_id")).intValue();
        int bobPartner = ((Number) r.root.read(ResDefs.RES_USERS, bob, "partner_id")).intValue();
        Env a = new Env(r.mgr.current(), r.store, alice);
        isTrue(r.bus.authorized(alice, "database"));
        isTrue(r.bus.authorized(alice, BusService.userChannel(alice)));
        isTrue(r.bus.authorized(alice, BusService.partnerChannel(alicePartner)));
        isFalse(r.bus.authorized(alice, BusService.userChannel(bob)));
        isFalse(r.bus.authorized(alice, BusService.partnerChannel(bobPartner)));
        isFalse(r.bus.authorized(alice, "[\"mail.channel\",1]"));
        throwsOf(SecurityException.class, () -> r.bus.poll(a, List.of(BusService.userChannel(bob)), 0, 10));
        throwsOf(SecurityException.class, () -> r.bus.sendMessage(a, BusService.userChannel(bob), "x"));
        throwsOf(IllegalArgumentException.class, () -> r.bus.channel("not-a-channel"));
        isTrue(r.bus.authorized(Env.SUPERUSER_ID, BusService.userChannel(bob)));
    }

    @Test("Given a superuser caller; when send_notification targets users; then each user polls only their own notification")
    public void sendNotificationTargetsUserChannels() throws Exception {
        Runtime r = new Runtime();
        int alice = r.user("alice");
        int bob = r.user("bob");
        List<BusService.BusMessage> sent = r.bus.sendNotification(r.root, List.of(alice, bob), "{\"title\":\"hi\"}");
        eq(sent.size(), 2);
        eq(r.bus.poll(new Env(r.mgr.current(), r.store, alice),
                List.of(BusService.userChannel(alice)), 0, 10).size(), 1);
        eq(r.bus.poll(new Env(r.mgr.current(), r.store, bob),
                List.of(BusService.userChannel(bob)), 0, 10).size(), 1);
        throwsOf(SecurityException.class, () -> r.bus.sendNotification(
                new Env(r.mgr.current(), r.store, alice), List.of(bob), "spoof"));
    }

    @Test("Given two bus services sharing a store and an in-memory signal; when one sends; then peer subscribers fan out safely")
    public void localSubscriberAndRemoteSignalFanOut() throws Exception {
        Runtime r = new Runtime();
        int alice = r.user("alice");
        int bob = r.user("bob");
        List<String> payloads = new CopyOnWriteArrayList<>();
        BusSignal signal = new BusSignal() {
            final List<java.util.function.Consumer<String>> listeners = new ArrayList<>();
            @Override public void publish(String payload) {
                for (var l : listeners) l.accept(payload);
            }
            @Override public void listen(java.util.function.Consumer<String> listener) {
                listeners.add(listener);
            }
        };
        BusService peer = new BusService(r.mgr.current(), r.store).withSignal(signal);
        r.bus.withSignal(signal);
        List<BusService.BusMessage> received = new CopyOnWriteArrayList<>();
        peer.subscribe(new BusService.Subscriber() {
            @Override public int uid() { return alice; }
            @Override public void accept(BusService.BusMessage m) { received.add(m); }
        });
        peer.subscribe(new BusService.Subscriber() {
            @Override public int uid() { return bob; }
            @Override public void accept(BusService.BusMessage m) { payloads.add(m.message()); }
        });
        r.bus.sendNotification(r.root, List.of(alice), "for-alice");
        eq(received.size(), 1);
        eq(received.get(0).message(), "for-alice");
        eq(payloads.size(), 0);
        r.bus.sendMessage(r.root, "database", "everyone");
        eq(payloads.size(), 1);
        eq(payloads.get(0), "everyone");
        eq(received.size(), 2);
    }

    @Test("Given a running JodooServer with bus enabled; when a client long-polls; then it waits for notifications and enforces auth")
    public void longPollingWaitsAndRejectsUnauthorized() throws Exception {
        Runtime r = new Runtime();
        int alice = r.user("alice");
        int bob = r.user("bob");
        ServerConfig config = ServerConfig.builder().busEnabled(true)
                .authMode("user").busLongPollTimeoutMillis(5_000).build();
        RpcServer rpc = new RpcServer(r.mgr, r.store, new ModuleManager(r.mgr, r.store),
                true, true, true);
        JodooServer server = new JodooServer(rpc, config);
        int port = server.start();
        try {
            String cookie = authCookie(server, "alice");
            HttpClient client = HttpClient.newHttpClient();
            String unauthorized = Json.stringify(Map.of("params", Map.of(
                    "channels", List.of(BusService.userChannel(bob)), "last", 0, "timeout", 0)));
            HttpResponse<String> denied = client.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/longpolling/poll"))
                            .header("Content-Type", "application/json").header("Cookie", cookie)
                            .POST(HttpRequest.BodyPublishers.ofString(unauthorized)).build(),
                    HttpResponse.BodyHandlers.ofString());
            eq(denied.statusCode(), 403);
            HttpResponse<String> anon = client.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/longpolling/poll"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(unauthorized)).build(),
                    HttpResponse.BodyHandlers.ofString());
            eq(anon.statusCode(), 401);

            String poll = Json.stringify(Map.of("params", Map.of(
                    "channels", List.of(BusService.userChannel(alice)), "last", 0, "timeout", 3_000)));
            CompletableFuture<HttpResponse<String>> pending = client.sendAsync(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/longpolling/poll"))
                            .header("Content-Type", "application/json").header("Cookie", cookie)
                            .POST(HttpRequest.BodyPublishers.ofString(poll)).build(),
                    HttpResponse.BodyHandlers.ofString());
            Thread.sleep(150);
            r.bus.sendNotification(r.root, List.of(alice), "{\"kind\":\"record_update\"}");
            HttpResponse<String> result = pending.get(5, TimeUnit.SECONDS);
            eq(result.statusCode(), 200);
            List<?> messages = (List<?>) Json.parse(result.body());
            eq(messages.size(), 1);
            eq(String.valueOf(((Map<?, ?>) messages.get(0)).get("message")), "{\"kind\":\"record_update\"}");
        } finally {
            server.stop();
        }
    }

    @Test("Given an authenticated WebSocket client; when it subscribes and receives a notification; then ping and close follow RFC 6455")
    public void webSocketHandshakeSubscribeNotifyAndPingPong() throws Exception {
        Runtime r = new Runtime();
        int alice = r.user("alice");
        ServerConfig config = ServerConfig.builder().busEnabled(true)
                .authMode("user").busPingIntervalMillis(1_000).busMaxFrameBytes(4_096).build();
        RpcServer rpc = new RpcServer(r.mgr, r.store, new ModuleManager(r.mgr, r.store),
                true, true, true);
        BusService serverBus = rpc.enableBus();
        JodooServer server = new JodooServer(rpc, config);
        int port = server.start();
        try {
            String cookie = authCookie(server, "alice");
            CountDownLatch subscribed = new CountDownLatch(1);
            CountDownLatch message = new CountDownLatch(1);
            CountDownLatch pong = new CountDownLatch(1);
            AtomicReference<String> payload = new AtomicReference<>();
            StringBuilder text = new StringBuilder();
            WebSocket.Listener listener = new WebSocket.Listener() {
                @Override public void onOpen(WebSocket ws) { ws.request(1); }
                @Override public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                    text.append(data);
                    if (last) {
                        String json = text.toString();
                        text.setLength(0);
                        Map<String, Object> event = Json.object(json);
                        if ("subscribed".equals(event.get("event"))) subscribed.countDown();
                        if ("message".equals(event.get("event"))) {
                            payload.set(json);
                            message.countDown();
                        }
                    }
                    ws.request(1);
                    return null;
                }
                @Override public CompletionStage<?> onPong(WebSocket ws, java.nio.ByteBuffer data) {
                    pong.countDown();
                    ws.request(1);
                    return null;
                }
            };
            java.net.http.WebSocket ws = HttpClient.newHttpClient().newWebSocketBuilder()
                    .header("Cookie", cookie)
                    .buildAsync(URI.create("ws://127.0.0.1:" + server.busPort() + "/websocket"), listener)
                    .get(5, TimeUnit.SECONDS);
            try {
                ws.sendText(Json.stringify(Map.of("event", "subscribe",
                        "channels", List.of(BusService.userChannel(alice)))), true).get(5, TimeUnit.SECONDS);
                isTrue(subscribed.await(5, TimeUnit.SECONDS));
                serverBus.sendNotification(r.root, List.of(alice), "{\"kind\":\"chat\"}");
                isTrue(message.await(5, TimeUnit.SECONDS));
                isTrue(payload.get().contains("chat"));
                ws.sendPing(ByteBuffer.allocate(0)).get(5, TimeUnit.SECONDS);
                isTrue(pong.await(5, TimeUnit.SECONDS));
                eq(server.stats().get("busConnections"), 1);
            } finally {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").get(5, TimeUnit.SECONDS);
            }
        } finally {
            server.stop();
        }
    }

    @Test("Given a WebSocket server with a 128-byte frame limit; when handshakes or frames are hostile; then they are rejected")
    public void webSocketRejectsHostileHandshakeAndOversizedFrames() throws Exception {
        Runtime r = new Runtime();
        r.user("alice");
        ServerConfig config = ServerConfig.builder().busEnabled(true)
                .authMode("user").busMaxFrameBytes(128).build();
        RpcServer rpc = new RpcServer(r.mgr, r.store, new ModuleManager(r.mgr, r.store),
                true, true, true);
        JodooServer server = new JodooServer(rpc, config);
        int port = server.start();
        try {
            String key = Base64.getEncoder().encodeToString("0123456789abcdef".getBytes(StandardCharsets.US_ASCII));
            String badKey = "GET /websocket HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\n"
                    + "Connection: Upgrade\r\nSec-WebSocket-Key: short\r\nSec-WebSocket-Version: 13\r\n\r\n";
            try (Socket s = new Socket("127.0.0.1", server.busPort())) {
                s.getOutputStream().write(badKey.getBytes(StandardCharsets.ISO_8859_1));
                s.getOutputStream().flush();
                String status = handshakeStatus(s.getInputStream());
                isTrue(status.startsWith("HTTP/1.1 400"), status);
            }
            String noAuth = "GET /websocket HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\n"
                    + "Connection: Upgrade\r\nSec-WebSocket-Key: " + key
                    + "\r\nSec-WebSocket-Version: 13\r\n\r\n";
            try (Socket s = new Socket("127.0.0.1", server.busPort())) {
                s.getOutputStream().write(noAuth.getBytes(StandardCharsets.ISO_8859_1));
                s.getOutputStream().flush();
                String status = handshakeStatus(s.getInputStream());
                isTrue(status.startsWith("HTTP/1.1 401"), status);
            }
            String cookie = authCookie(server, "alice");
            String good = "GET /websocket HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\n"
                    + "Connection: Upgrade\r\nSec-WebSocket-Key: " + key
                    + "\r\nSec-WebSocket-Version: 13\r\nCookie: " + cookie + "\r\n\r\n";
            try (Socket s = new Socket("127.0.0.1", server.busPort())) {
                OutputStream os = s.getOutputStream();
                os.write(good.getBytes(StandardCharsets.ISO_8859_1));
                os.flush();
                isTrue(handshakeStatus(s.getInputStream()).startsWith("HTTP/1.1 101"));
                // Unmasked text frame: must be rejected and connection closed.
                os.write(new byte[] { (byte) 0x81, 0x02, '{', '}' });
                os.flush();
                s.setSoTimeout(2_000);
                int b = s.getInputStream().read();
                isTrue(b < 0 || b == 0x88, "unexpected byte 0x" + Integer.toHexString(b));
            }
            try (Socket s = new Socket("127.0.0.1", server.busPort())) {
                OutputStream os = s.getOutputStream();
                os.write(good.getBytes(StandardCharsets.ISO_8859_1));
                os.flush();
                isTrue(handshakeStatus(s.getInputStream()).startsWith("HTTP/1.1 101"));
                // Masked text frame declaring 200 bytes > maxFrameBytes 128.
                os.write(new byte[] { (byte) 0x81, (byte) 0xFE, 0x00, (byte) 200, 0, 0, 0, 0 });
                os.flush();
                s.setSoTimeout(2_000);
                int b = s.getInputStream().read();
                isTrue(b < 0 || b == 0x88, "unexpected byte 0x" + Integer.toHexString(b));
            }
        } finally {
            server.stop();
        }
    }

    @Test("Given a JodooServer created with default configuration; then the bus stays disabled")
    public void busConfigDisabledByDefault() throws Exception {
        isFalse(ServerConfig.defaults().busEnabled());
        Runtime r = new Runtime();
        JodooServer server = new JodooServer(new RpcServer(r.mgr, r.store,
                new ModuleManager(r.mgr, r.store), true, true, true));
        int port = server.start();
        try {
            eq(server.busPort(), 0);
            HttpResponse<String> res = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/longpolling/poll"))
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            eq(res.statusCode(), 404);
        } finally {
            server.stop();
        }
    }

    @Test("Given a bus-enabled runtime with a mail.thread model and followers; when I write values and post chatter; then record_update notifications reach author and follower channels and roll back with the transaction")
    public void automaticBusNotificationsOnWriteAndChatter() throws Exception {
        List<ModelDef> defs = new ArrayList<>(jodoo.core.test.Fixtures.resCompatibleModels());
        defs.addAll(MailDefs.defs());
        defs.add(ModelDef.define("doc", "doc.ticket")
                .inherit(MailDefs.THREAD)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("open", "done").defaultValue("open").track(true).build())
                .build());
        RegistryManager mgr = RegistryPresets.withResModels(defs);
        for (ModelDef d : BusDefs.defs()) mgr.addModel(d);
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        Env root = new Env(mgr.current(), store);
        int company = BddSupport.resCompany(root, "Alpha", BddSupport.resCurrency(root, "USD", "$"));
        int group = BddSupport.resGroup(root, "Internal User", null);
        BddSupport.resUser(root, "admin", "admin", company, List.of(group)); // id 1
        int alicePartner = root.create(ResDefs.RES_PARTNER, Map.of("name", "Alice"));
        int alice = BddSupport.resUser(root, "alice", "alice", company, List.of(group));
        root.write(ResDefs.RES_USERS, List.of(alice), Map.of("partner_id", alicePartner));
        int bobPartner = root.create(ResDefs.RES_PARTNER, Map.of("name", "Bob"));
        int bob = BddSupport.resUser(root, "bob", "bob", company, List.of(group));
        root.write(ResDefs.RES_USERS, List.of(bob), Map.of("partner_id", bobPartner));

        int ticket = root.create("doc.ticket", Map.of("name", "Printer", "state", "open"));
        root.invoke("doc.ticket", List.of(ticket), "message_subscribe", List.of(bobPartner));
        BusService bus = new BusService(mgr.current(), store);
        mgr.busHook(bus);
        mgr.trackHook(MailTrackHook.INSTANCE);
        eq(store.ids(BusDefs.BUS).size(), 0);
        Env aliceEnv = new Env(mgr.current(), store, alice);
        aliceEnv.write("doc.ticket", List.of(ticket), Map.of("state", "done"));

        // One write notification + one chatter notification to alice, one follower notification to bob.
        eq(store.ids(BusDefs.BUS).size(), 3);
        List<BusService.BusMessage> forAlice = bus.poll(aliceEnv,
                List.of(BusService.userChannel(alice)), 0, 10);
        eq(forAlice.size(), 2);
        Map<String, Object> chatter = Json.object(forAlice.get(0).message());
        eq(chatter.get("message_type"), "notification");
        eq(chatter.get("tracked_field"), "state");
        isTrue(!forAlice.get(0).message().contains("\"body\""));
        Map<String, Object> write = Json.object(forAlice.get(1).message());
        eq(write.get("kind"), "record_update");
        eq(write.get("res_model"), "doc.ticket");
        eq(write.get("fields"), List.of("state"));
        List<BusService.BusMessage> forBob = bus.poll(new Env(mgr.current(), store, bob),
                List.of(BusService.partnerChannel(bobPartner)), 0, 10);
        eq(forBob.size(), 1);
        eq(Json.object(forBob.get(0).message()).get("tracked_field"), "state");

        aliceEnv.withContext(Map.of("skip_automation", true))
                .write("doc.ticket", List.of(ticket), Map.of("name", "Skipped"));
        eq(store.ids(BusDefs.BUS).size(), 3);
        throwsOf(IllegalStateException.class, () -> aliceEnv.inTransaction(() -> {
            aliceEnv.write("doc.ticket", List.of(ticket), Map.of("name", "Rolled back"));
            throw new IllegalStateException("abort");
        }));
        eq(store.ids(BusDefs.BUS).size(), 3);
        eq(aliceEnv.read("doc.ticket", ticket, "name"), "Skipped");
    }

    @Test("Given a running RPC server with bus enabled; when bus.send_notification is called; then only authorized user channels receive it")
    public void busSendNotificationRpc() throws Exception {
        Runtime r = new Runtime();
        int alice = r.user("alice");
        int bob = r.user("bob");
        RpcServer rpc = new RpcServer(r.mgr, r.store, new ModuleManager(r.mgr, r.store),
                true, true, true);
        BusService serverBus = rpc.enableBus();
        String call = Json.stringify(Map.of("jsonrpc", "2.0", "id", 1, "method", "call",
                "params", Map.of("model", BusDefs.BUS, "method", "send_notification",
                        "uid", 1, "args", List.of(List.of(alice), "{\"kind\":\"reload\"}"))));
        RpcServer.Reply ok = rpc.handleJsonRpc(call, null);
        eq(ok.status(), 200);
        isTrue(!ok.json().contains("\"error\""));
        List<BusService.BusMessage> forAlice = serverBus.poll(new Env(r.mgr.current(), r.store, alice),
                List.of(BusService.userChannel(alice)), 0, 10);
        eq(forAlice.size(), 1);
        eq(forAlice.get(0).message(), "{\"kind\":\"reload\"}");
        eq(serverBus.poll(new Env(r.mgr.current(), r.store, bob),
                List.of(BusService.userChannel(bob)), 0, 10).size(), 0);

        String crossUser = Json.stringify(Map.of("jsonrpc", "2.0", "id", 2, "method", "call",
                "params", Map.of("model", BusDefs.BUS, "method", "send_notification",
                        "uid", alice, "args", List.of(List.of(bob), "{\"kind\":\"reload\"}"))));
        RpcServer.Reply denied = rpc.handleJsonRpc(crossUser, null);
        eq(denied.status(), 400);
        isTrue(denied.json().contains("cannot notify another user"));
    }

    /** Reads a complete HTTP status line plus headers, leaving the stream at the frame boundary. */
    private static String handshakeStatus(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) >= 0) {
            out.write(b);
            byte[] bytes = out.toByteArray();
            int len = bytes.length;
            if (len >= 4 && bytes[len - 4] == '\r' && bytes[len - 3] == '\n'
                    && bytes[len - 2] == '\r' && bytes[len - 1] == '\n') break;
        }
        String text = out.toString(StandardCharsets.ISO_8859_1);
        return text.substring(0, text.indexOf("\r\n"));
    }
}
