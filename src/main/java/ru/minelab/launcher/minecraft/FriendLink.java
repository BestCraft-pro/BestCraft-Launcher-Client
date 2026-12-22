package ru.minelab.launcher.minecraft;

import java.io.*;
import java.net.*;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Single-use authenticated connection. The bearer never enters the WebSocket protocol. */
public final class FriendLink implements WorldChannel, WebSocket.Listener {
    private static final int MAX_FRAME = 32 * 1024;
    private static final Object CLOSED = new Object();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final BlockingQueue<Object> frames = new ArrayBlockingQueue<>(2);
    private final ByteArrayOutputStream partial = new ByteArrayOutputStream();
    private final StringBuilder text = new StringBuilder();
    private volatile WebSocket socket;
    private volatile ServerSocket listener;
    private volatile Socket local;

    private FriendLink() {}

    public static FriendLink open(HttpClient http, URI endpoint, String pass) throws IOException, InterruptedException {
        var link = new FriendLink();
        if (!"wss".equals(endpoint.getScheme()) && !("ws".equals(endpoint.getScheme()) && "127.0.0.1".equals(endpoint.getHost())))
            throw new IOException("Нужно защищённое соединение с BestCraft.");
        var connect = http.newWebSocketBuilder().header("X-BestCraft-Pass", pass).connectTimeout(Duration.ofSeconds(10)).buildAsync(endpoint, link);
        try {
            link.socket = connect.get(12, TimeUnit.SECONDS);
            link.send("START");
            return link;
        } catch (ExecutionException | TimeoutException | IOException | RuntimeException error) {
            link.close();
            connect.cancel(true);
            throw new IOException("Сервис совместной игры сейчас недоступен.");
        } catch (InterruptedException stopped) {
            link.close();
            connect.cancel(true);
            throw stopped;
        }
    }

    @Override public void onOpen(WebSocket ws) {
        socket = ws;
        if (closed.get()) ws.abort();
        else ws.request(1);
    }

    @Override public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer bytes, boolean last) {
        if (bytes.remaining() > MAX_FRAME - partial.size()) { close(); return null; }
        byte[] chunk = new byte[bytes.remaining()];
        bytes.get(chunk);
        partial.writeBytes(chunk);
        if (!last) ws.request(1);
        else {
            if (partial.size() == 0 || !frames.offer(partial.toByteArray())) close();
            partial.reset();
        }
        return null;
    }

    @Override public CompletionStage<?> onText(WebSocket ws, CharSequence part, boolean last) {
        if (text.length() + part.length() > 160) { close(); return null; }
        text.append(part);
        if (!last) ws.request(1);
        else {
            if (!frames.offer(text.toString())) close();
            text.setLength(0);
        }
        return null;
    }

    @Override public CompletionStage<?> onClose(WebSocket ws, int status, String reason) { close(); return null; }
    @Override public void onError(WebSocket ws, Throwable error) { close(); }

    private Object receive() throws IOException {
        try {
            var next = frames.poll(WorldLink.TIMEOUT, TimeUnit.MILLISECONDS);
            if (next == null) throw new SocketTimeoutException();
            if (next == CLOSED || closed.get()) throw new EOFException();
            socket.request(1);
            return next;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        }
    }

    private void send(Object data) throws IOException {
        try {
            var sent = data instanceof String s ? socket.sendText(s, true)
                    : socket.sendBinary((ByteBuffer) data, true);
            sent.get(12, TimeUnit.SECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        } catch (ExecutionException | TimeoutException | RuntimeException error) {
            throw new IOException("Не удалось передать данные игры.");
        }
    }

    @Override public String invite() throws IOException {
        if (receive() instanceof String code) return WorldLink.normalize(code);
        throw new EOFException();
    }

    @Override public String awaitGuest() throws IOException {
        if (receive() instanceof String message && message.matches("GUEST [A-Za-z0-9._-]{1,80} [A-Za-z0-9_]{3,16}")) {
            String[] parts = message.split(" ");
            return "@" + parts[1] + " · ник в игре " + parts[2];
        }
        throw new EOFException();
    }

    @Override public void answer(WorldPack pack) throws IOException {
        if (pack == null) { close(); return; }
        var data = new ByteArrayOutputStream();
        pack.write(new DataOutputStream(data));
        send(ByteBuffer.wrap(data.toByteArray()));
    }

    @Override public WorldPack request(String invitation, String name) throws IOException {
        if (!(receive() instanceof byte[] data)) throw new EOFException();
        var input = new DataInputStream(new ByteArrayInputStream(data));
        var pack = WorldPack.read(input);
        if (input.available() != 0) throw new IOException("Не удалось проверить состав сборки.");
        return pack;
    }

    @Override public void host(GameSession.Running game, int port) throws IOException {
        if (!"READY".equals(receive()) || WorldLink.publishedPort(game) != port) throw new IOException("Мир уже закрыт.");
        try (var connection = new Socket()) {
            local = connection;
            if (closed.get()) throw new EOFException();
            connection.connect(new InetSocketAddress("127.0.0.1", port), 4000);
            bridge(connection);
        } finally { close(); }
    }

    @Override public int listen() throws IOException {
        listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        listener.setSoTimeout(WorldLink.TIMEOUT);
        if (closed.get()) { listener.close(); throw new EOFException(); }
        return listener.getLocalPort();
    }

    @Override public void guest() throws IOException {
        try (var connection = listener.accept()) {
            local = connection;
            listener.close();
            if (closed.get()) throw new EOFException();
            send("READY");
            bridge(connection);
        } finally { close(); }
    }

    private void bridge(Socket game) throws IOException {
        game.setTcpNoDelay(true);
        var outgoing = Thread.startVirtualThread(() -> {
            try {
                var in = game.getInputStream();
                byte[] chunk = new byte[MAX_FRAME];
                for (int n; (n = in.read(chunk)) != -1; ) send(ByteBuffer.wrap(chunk, 0, n));
            } catch (IOException ignored) { /* either peer can leave */ }
            finally { close(); }
        });
        try {
            var out = game.getOutputStream();
            while (receive() instanceof byte[] frame) out.write(frame);
        } finally {
            outgoing.interrupt();
            close();
        }
    }

    @Override public boolean isClosed() { return closed.get(); }

    @Override public void close() {
        if (closed.getAndSet(true)) return;
        frames.offer(CLOSED);
        try { if (listener != null) listener.close(); } catch (IOException ignored) { }
        try { if (local != null) local.close(); } catch (IOException ignored) { }
        if (socket != null) socket.abort();
    }
}
