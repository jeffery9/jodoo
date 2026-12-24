package jodoo.core.bus;

import jodoo.core.http.SessionStore;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Pure-JDK RFC 6455 WebSocket server for notification bus delivery.
 * Runs on a dedicated {@link ServerSocket} because {@code com.sun.net.httpserver.HttpServer}
 * does not expose raw sockets for upgrade. Client frames must be masked, control frames
 * are answered, and connection, frame, header and idle limits are enforced.
 */
public final class WebSocketServer {
    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int MAX_HANDSHAKE_BYTES = 8_192;
    private static final int OP_CONT = 0x0, OP_TEXT = 0x1, OP_BINARY = 0x2,
            OP_CLOSE = 0x8, OP_PING = 0x9, OP_PONG = 0xA;

    private final BusService bus;
    private final SessionStore sessions;
    private final String authMode;
    private final String host;
    private final int port;
    private final int maxConnections;
    private final int maxFrameBytes;
    private final long pingIntervalMillis;
    private final Semaphore permits;
    private final Set<Connection> connections = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket server;
    private Thread acceptThread;

    public WebSocketServer(BusService bus, SessionStore sessions, String authMode,
                           String host, int port, int maxConnections, int maxFrameBytes,
                           long pingIntervalMillis) {
        if (bus == null || host == null || maxConnections < 1 || maxFrameBytes < 64
                || pingIntervalMillis < 1_000)
            throw new IllegalArgumentException("invalid WebSocket server configuration");
        this.bus = bus;
        this.sessions = sessions;
        this.authMode = authMode == null ? "none" : authMode;
        this.host = host;
        this.port = port;
        this.maxConnections = maxConnections;
        this.maxFrameBytes = maxFrameBytes;
        this.pingIntervalMillis = pingIntervalMillis;
        this.permits = new Semaphore(maxConnections, true);
    }

    /** Starts listening and returns the bound port (ephemeral when port is 0). */
    public synchronized int start() throws IOException {
        if (running.get()) throw new IllegalStateException("WebSocket server already started");
        server = new ServerSocket();
        server.bind(new InetSocketAddress(host, port));
        running.set(true);
        acceptThread = new Thread(this::acceptLoop, "jodoo-ws-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        return server.getLocalPort();
    }

    public int port() { return server == null ? port : server.getLocalPort(); }
    public boolean running() { return running.get(); }
    public int connectionCount() { return connections.size(); }

    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) return;
        try { server.close(); }
        catch (IOException ignored) { }
        for (Connection c : connections) c.close();
        connections.clear();
        if (acceptThread != null) acceptThread.interrupt();
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                Socket socket = server.accept();
                if (!permits.tryAcquire()) {
                    writeHttp(socket, "HTTP/1.1 503 Service Unavailable\r\n"
                            + "Content-Length: 0\r\nConnection: close\r\n\r\n");
                    socket.close();
                    continue;
                }
                Connection c = new Connection(socket);
                connections.add(c);
                Thread t = new Thread(c::run, "jodoo-ws-conn");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (running.get()) continue;
                break;
            }
        }
    }

    /** Parses an RFC 6455 handshake and returns the authenticated uid, or null when rejected. */
    private Integer handshake(Socket socket, InputStream in, OutputStream out) throws IOException {
        socket.setSoTimeout(5_000);
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        byte[] buf = new byte[512];
        int headerEnd = -1;
        while (raw.size() < MAX_HANDSHAKE_BYTES) {
            int n = in.read(buf);
            if (n < 0) return null;
            raw.write(buf, 0, n);
            byte[] bytes = raw.toByteArray();
            String text = new String(bytes, StandardCharsets.ISO_8859_1);
            headerEnd = text.indexOf("\r\n\r\n");
            if (headerEnd >= 0) break;
        }
        if (headerEnd < 0) {
            writeHttp(socket, "HTTP/1.1 431 Request Header Fields Too Large\r\n"
                    + "Content-Length: 0\r\nConnection: close\r\n\r\n");
            return null;
        }
        byte[] all = raw.toByteArray();
        String head = new String(all, 0, headerEnd, StandardCharsets.ISO_8859_1);
        String[] lines = head.split("\r\n");
        if (lines.length == 0 || !lines[0].startsWith("GET ") || !lines[0].contains(" HTTP/1.")) {
            writeHttp(socket, "HTTP/1.1 405 Method Not Allowed\r\n"
                    + "Content-Length: 0\r\nConnection: close\r\n\r\n");
            return null;
        }
        Map<String, String> headers = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0)
                headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT),
                        lines[i].substring(colon + 1).trim());
        }
        String key = headers.get("sec-websocket-key");
        String version = headers.get("sec-websocket-version");
        String upgrade = headers.get("upgrade");
        String connection = headers.get("connection");
        if (key == null || !"13".equals(version) || upgrade == null
                || !upgrade.toLowerCase(Locale.ROOT).contains("websocket")
                || connection == null || !connection.toLowerCase(Locale.ROOT).contains("upgrade")
                || !validKey(key)) {
            writeHttp(socket, "HTTP/1.1 400 Bad Request\r\n"
                    + "Content-Length: 0\r\nConnection: close\r\n\r\n");
            return null;
        }
        int uid;
        if ("user".equals(authMode)) {
            SessionStore.Session s = sessions == null ? null
                    : sessions.get(SessionStore.sessionId(headers.get("cookie")));
            if (s == null) {
                writeHttp(socket, "HTTP/1.1 401 Unauthorized\r\n"
                        + "Content-Length: 0\r\nConnection: close\r\n\r\n");
                return null;
            }
            uid = s.uid();
            String queryUid = queryParam(lines[0], "uid");
            if (queryUid != null) {
                try { if (Integer.parseInt(queryUid) != uid) uid = -1; }
                catch (NumberFormatException e) { uid = -1; }
            }
            if (uid < 0) {
                writeHttp(socket, "HTTP/1.1 401 Unauthorized\r\n"
                        + "Content-Length: 0\r\nConnection: close\r\n\r\n");
                return null;
            }
        } else {
            String queryUid = queryParam(lines[0], "uid");
            uid = Env.SUPERUSER_ID;
            if (queryUid != null) {
                try { uid = Integer.parseInt(queryUid); }
                catch (NumberFormatException e) { uid = -1; }
            }
            if (uid < 1) {
                writeHttp(socket, "HTTP/1.1 400 Bad Request\r\n"
                        + "Content-Length: 0\r\nConnection: close\r\n\r\n");
                return null;
            }
        }
        String accept = acceptKey(key);
        String response = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
        out.write(response.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        return uid;
    }

    private static boolean validKey(String key) {
        try { return Base64.getDecoder().decode(key).length == 16; }
        catch (IllegalArgumentException e) { return false; }
    }

    private static String acceptKey(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1")
                    .digest((key + GUID).getBytes(StandardCharsets.US_ASCII));
            return Base64.getEncoder().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 required for RFC 6455", e);
        }
    }

    private static String queryParam(String requestLine, String name) {
        int q = requestLine.indexOf('?');
        if (q < 0) return null;
        String query = requestLine.substring(q + 1, Math.max(q + 1, requestLine.lastIndexOf(' ')));
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && name.equals(part.substring(0, eq))) return part.substring(eq + 1);
        }
        return null;
    }

    private static void writeHttp(Socket socket, String response) {
        try {
            socket.setSoTimeout(1_000);
            OutputStream os = socket.getOutputStream();
            os.write(response.getBytes(StandardCharsets.ISO_8859_1));
            os.flush();
        } catch (IOException ignored) { }
    }

    /** One authenticated WebSocket connection with reader and writer threads. */
    private final class Connection implements BusService.Subscriber {
        private final Socket socket;
        private final Set<String> channels = ConcurrentHashMap.newKeySet();
        private final LinkedBlockingQueue<String> outbound = new LinkedBlockingQueue<>();
        private final Object writeLock = new Object();
        private volatile int uid;
        private volatile long lastPong = System.nanoTime();
        private volatile boolean closed;

        Connection(Socket socket) { this.socket = socket; }

        @Override public int uid() { return uid; }

        @Override public void accept(BusService.BusMessage m) {
            if (closed || !channels.contains(m.channel())) return;
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("event", "message");
            event.put("message", m.toMap());
            outbound.add(Json.stringify(event));
        }

        void close() {
            if (closed) return;
            closed = true;
            channels.clear();
            outbound.clear();
            bus.unsubscribe(this);
            try { socket.close(); }
            catch (IOException ignored) { }
            connections.remove(this);
            permits.release();
        }

        void sendText(String text) {
            if (closed || text.length() > maxFrameBytes) return;
            outbound.add(text);
        }

        private void sendFrameNow(int opcode, byte[] payload) throws IOException {
            if (payload.length > maxFrameBytes) throw new IOException("frame exceeds limit");
            OutputStream os = socket.getOutputStream();
            os.write(0x80 | opcode);
            if (payload.length <= 125) os.write(payload.length);
            else if (payload.length <= 65_535) {
                os.write(126);
                os.write(payload.length >>> 8);
                os.write(payload.length);
            } else {
                os.write(127);
                for (int i = 7; i >= 0; i--) os.write((int) (payload.length >>> (8 * i)) & 0xff);
            }
            os.write(payload);
            os.flush();
        }

        void run() {
            Thread writer = null;
            try {
                InputStream in = socket.getInputStream();
                Integer authUid = handshake(socket, in, socket.getOutputStream());
                if (authUid == null) { close(); return; }
                uid = authUid;
                bus.subscribe(this);
                socket.setSoTimeout(1_000);
                writer = new Thread(this::writeLoop, "jodoo-ws-writer");
                writer.setDaemon(true);
                writer.start();
                while (!closed && running.get()) {
                    try {
                        Frame frame = readFrame(in);
                        if (frame == null) break;
                        handle(frame);
                    } catch (java.net.SocketTimeoutException e) {
                        // lets idle connections observe stop() and ping timing in the writer
                    }
                }
            } catch (IOException | RuntimeException e) {
                // hostile frame, oversized payload or closed socket: RFC 6455 close 1002
                try {
                    synchronized (writeLock) {
                        sendFrameNow(OP_CLOSE, new byte[] { 0x03, (byte) 0xEA });
                    }
                } catch (IOException ignored) { }
            } finally {
                closed = true;
                bus.unsubscribe(this);
                try { socket.close(); }
                catch (IOException ignored) { }
                if (writer != null) writer.interrupt();
                connections.remove(this);
                permits.release();
            }
        }

        private void writeLoop() {
            long lastPing = System.nanoTime();
            while (!closed && running.get()) {
                try {
                    String text = outbound.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                    if (text != null) {
                        synchronized (writeLock) {
                            sendFrameNow(OP_TEXT, text.getBytes(StandardCharsets.UTF_8));
                        }
                    }
                    long now = System.nanoTime();
                    if (now - lastPing >= java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(pingIntervalMillis)) {
                        lastPing = now;
                        synchronized (writeLock) { sendFrameNow(OP_PING, new byte[0]); }
                    }
                    if (now - lastPong > java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(2 * pingIntervalMillis)) {
                        closed = true;
                        socket.close();
                        break;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (IOException e) {
                    closed = true;
                    break;
                }
            }
        }

        private void handle(Frame frame) throws IOException {
            switch (frame.opcode) {
                case OP_CLOSE -> {
                    synchronized (writeLock) { sendFrameNow(OP_CLOSE, new byte[0]); }
                    closed = true;
                }
                case OP_PING -> {
                    synchronized (writeLock) { sendFrameNow(OP_PONG, frame.payload); }
                }
                case OP_PONG -> lastPong = System.nanoTime();
                case OP_TEXT -> command(utf8(frame.payload));
                default -> {
                    synchronized (writeLock) { sendFrameNow(OP_CLOSE, new byte[0]); }
                    closed = true;
                }
            }
        }

        private void command(String raw) {
            Map<String, Object> req;
            try { req = Json.object(raw); }
            catch (Exception e) { sendText(Json.stringify(Map.of("event", "error", "error", "invalid JSON"))); return; }
            String event = String.valueOf(req.get("event"));
            try {
                switch (event) {
                    case "subscribe" -> {
                        List<String> accepted = new ArrayList<>();
                        for (Object o : list(req.get("channels"))) {
                            String ch = String.valueOf(o);
                            if (!bus.authorized(uid, ch)) {
                                sendText(Json.stringify(Map.of("event", "error",
                                        "error", "channel not authorized")));
                                continue;
                            }
                            channels.add(BusService.channel(ch));
                            accepted.add(BusService.channel(ch));
                        }
                        sendText(Json.stringify(Map.of("event", "subscribed", "channels", accepted)));
                    }
                    case "unsubscribe" -> {
                        List<String> removed = new ArrayList<>();
                        for (Object o : list(req.get("channels"))) {
                            String ch = BusService.channel(String.valueOf(o));
                            channels.remove(ch);
                            removed.add(ch);
                        }
                        sendText(Json.stringify(Map.of("event", "unsubscribed", "channels", removed)));
                    }
                    case "poll" -> {
                        long last = req.get("last") instanceof Number n ? n.longValue() : 0L;
                        Env env = new Env(bus.registry(), bus.store(), uid);
                        List<Map<String, Object>> messages = new ArrayList<>();
                        for (BusService.BusMessage m : bus.poll(env, channels, last,
                                BusService.MAX_POLL_LIMIT)) messages.add(m.toMap());
                        sendText(Json.stringify(Map.of("event", "messages", "messages", messages)));
                    }
                    default -> sendText(Json.stringify(Map.of("event", "error", "error", "unknown event")));
                }
            } catch (IllegalArgumentException e) {
                sendText(Json.stringify(Map.of("event", "error", "error", e.getMessage())));
            }
        }

        /** Reads one masked client frame; returns null on clean EOF. */
        private Frame readFrame(InputStream in) throws IOException {
            int b1 = in.read();
            if (b1 < 0) return null;
            int b2 = in.read();
            if (b2 < 0) throw new IOException("truncated frame header");
            boolean fin = (b1 & 0x80) != 0;
            int rsv = b1 & 0x70;
            int opcode = b1 & 0x0F;
            boolean masked = (b2 & 0x80) != 0;
            long length = b2 & 0x7F;
            if (rsv != 0 || !masked || !fin || (opcode != OP_TEXT && opcode != OP_BINARY
                    && opcode != OP_CLOSE && opcode != OP_PING && opcode != OP_PONG))
                throw new IOException("invalid or unmasked WebSocket frame");
            if (length == 126) {
                length = ((long) in.read() << 8) | in.read();
            } else if (length == 127) {
                length = 0;
                for (int i = 0; i < 8; i++) length = (length << 8) | in.read();
            }
            if (length < 0 || length > maxFrameBytes) throw new IOException("frame exceeds limit");
            byte[] mask = in.readNBytes(4);
            if (mask.length != 4) throw new IOException("truncated masking key");
            byte[] payload = in.readNBytes((int) length);
            if (payload.length != length) throw new IOException("truncated frame payload");
            for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i % 4];
            return new Frame(opcode, payload);
        }
    }

    private record Frame(int opcode, byte[] payload) {}

    private static String utf8(byte[] bytes) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IOException("invalid UTF-8 payload", e);
        }
    }

    private static List<?> list(Object o) {
        return o instanceof List<?> l ? l : List.of();
    }
}
